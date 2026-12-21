package io.github.kigsmtua.milau.core.server;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.storage.JobNotFoundException;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.JobVersionConflictException;
import java.io.Serial;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.UnaryOperator;

/**
 * One job a server has claimed and is running, and the server's ownership of it.
 *
 * <p>Every storage write for the job, the lease renewals and the final outcome, happens under one
 * lock and uses the job as the previous write returned it, so the writes never race each other on
 * the job's version.
 *
 * <p>The server owns the job while its lease is surely valid. It tracks a local deadline on the
 * monotonic clock: the time the latest successful claim or renewal was <em>sent</em>, plus the lease
 * duration. Storage stamped the lease no earlier than that, so the lease cannot expire before the
 * deadline. Ownership is lost when a renewal is refused (the job changed, was deleted or was taken
 * by another claim), or when {@code margin} before the deadline arrives without a successful
 * renewal. Losing ownership interrupts the handler, so the job stops here before any other server
 * may claim it.
 */
final class RunningJob {

    /** How a running job's writes end. */
    enum Settlement {
        /** The outcome was stored. */
        STORED,
        /** Storage refused the write: the job changed under this server. */
        REFUSED,
        /** Storage could not be reached before the lease ran out; the job will run again. */
        ABANDONED
    }

    private final ReentrantLock writeLock = new ReentrantLock();
    private final CountDownLatch finished = new CountDownLatch(1);
    private final long leaseNanos;
    private final long marginNanos;

    /** The job as the latest write returned it. Written under {@link #writeLock}. */
    private volatile Job job;

    /** The {@link System#nanoTime()} before which the lease is surely valid. */
    private volatile long leaseDeadline;

    /** Set once the outcome is stored or refused; no write follows. Written under {@link #writeLock}. */
    private volatile boolean settled;

    /** Set once ownership is lost. Guarded by {@code this} for the handler's interrupt. */
    private volatile boolean lost;

    /** Set when the server shuts down and asks the handler to stop. */
    private volatile boolean stopped;

    /** The thread running the handler while it runs; guarded by {@code this}. */
    private Thread handlerThread;

    RunningJob(Job job, long claimSentAt, Duration leaseDuration, Duration margin) {
        this.job = job;
        this.leaseNanos = leaseDuration.toNanos();
        this.marginNanos = margin.toNanos();
        this.leaseDeadline = claimSentAt + leaseNanos;
    }

    Job job() {
        return job;
    }

    boolean isLost() {
        return lost;
    }

    boolean isStopped() {
        return stopped;
    }

    boolean isSettled() {
        return settled;
    }

    /** The {@link System#nanoTime()} from which the server no longer counts on holding the lease. */
    long abandonAt() {
        return leaseDeadline - marginNanos;
    }

    /** Marks the start of the handler on the current thread; a lost lease interrupts it from now on. */
    synchronized void enterHandler() {
        handlerThread = Thread.currentThread();
        if (lost || stopped) {
            handlerThread.interrupt();
        }
    }

    /** Marks the end of the handler: no interrupt follows, and any pending one is cleared. */
    void leaveHandler() {
        synchronized (this) {
            handlerThread = null;
        }
        Thread.interrupted();
    }

    /** Gives up ownership: the handler is interrupted and the job's failure is not stored. */
    synchronized void lose() {
        if (!lost && !settled) {
            lost = true;
            if (handlerThread != null) {
                handlerThread.interrupt();
            }
        }
    }

    /** Asks the handler to stop because the server shuts down; its lease is then released. */
    synchronized void stop() {
        stopped = true;
        if (handlerThread != null) {
            handlerThread.interrupt();
        }
    }

    /** Tells the lease keeper the job is done. */
    void finish() {
        finished.countDown();
    }

    /**
     * Waits until the job is done or {@code timeout} passes.
     *
     * @return {@code true} if the job is done
     */
    boolean awaitFinish(Duration timeout) throws InterruptedException {
        return finished.await(timeout.toNanos(), TimeUnit.NANOSECONDS);
    }

    /**
     * Renews the lease once.
     *
     * @return {@code true} if the lease was renewed; {@code false} if renewal failed or is over
     * @throws LeaseLostException if storage refused the renewal, so ownership is lost
     */
    boolean renew(JobStorage storage) {
        writeLock.lock();
        try {
            if (settled || lost) {
                return false;
            }
            long sentAt = System.nanoTime();
            job = storage.renewLease(job, Duration.ofNanos(leaseNanos));
            leaseDeadline = sentAt + leaseNanos;
            return true;
        } catch (JobVersionConflictException | JobNotFoundException | IllegalStateException e) {
            // The job changed, was deleted or is no longer PROCESSING: someone else owns it now.
            lose();
            throw new LeaseLostException(e);
        } finally {
            writeLock.unlock();
        }
    }

    /**
     * Stores the job's outcome with {@code write}, retrying while storage is unreachable until the
     * lease runs out.
     *
     * @param write the storage write, given the job as last stored
     * @param retryPause how long to wait between tries
     * @return how the writes ended
     * @throws RuntimeException the last storage error if the server gives up
     */
    Settlement settle(UnaryOperator<Job> write, Duration retryPause, OutcomeLog log) {
        while (true) {
            writeLock.lock();
            try {
                if (settled) {
                    return Settlement.REFUSED;
                }
                job = write.apply(job);
                settled = true;
                return Settlement.STORED;
            } catch (JobVersionConflictException | JobNotFoundException | IllegalStateException e) {
                settled = true;
                log.refused(job, e);
                return Settlement.REFUSED;
            } catch (RuntimeException e) {
                log.unreachable(job, e);
            } finally {
                writeLock.unlock();
            }
            if (System.nanoTime() - abandonAt() >= 0) {
                lose();
                return Settlement.ABANDONED;
            }
            try {
                Thread.sleep(retryPause);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                lose();
                return Settlement.ABANDONED;
            }
        }
    }

    /** Receives what happens to an outcome write, for logging. */
    interface OutcomeLog {

        /** Storage refused the write because the job changed. */
        void refused(Job job, RuntimeException cause);

        /** Storage could not be reached; the write is tried again. */
        void unreachable(Job job, RuntimeException cause);
    }

    /** Thrown by {@link #renew} when storage refused the renewal. */
    static final class LeaseLostException extends RuntimeException {

        @Serial
        private static final long serialVersionUID = 1L;

        LeaseLostException(RuntimeException cause) {
            super(cause.getMessage(), cause);
        }
    }
}
