package io.github.kigsmtua.milau.core.server;

import io.github.kigsmtua.milau.core.client.JobOutput;
import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobConstraints;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobLogLevel;
import io.github.kigsmtua.milau.core.job.JobLogLine;
import io.github.kigsmtua.milau.core.job.JobProgress;
import io.github.kigsmtua.milau.core.storage.JobNotFoundException;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Collects what one attempt of a job logs and reports, and stores it in batches. Writing only adds to
 * memory. The first write after a store starts a virtual thread that stores everything written within
 * the next {@link #STORE_INTERVAL}, so a job costs storage at most a few calls a second however much
 * it logs, and none when it logs nothing.
 *
 * <p>Memory is bounded: when storage cannot keep up, or is unreachable, the oldest lines are dropped
 * and a line that counts them takes their place. No failure here reaches the job.
 */
final class JobOutputBuffer implements JobOutput {

    private static final Logger LOG = LoggerFactory.getLogger(JobOutputBuffer.class);

    /** How long what a job writes waits, so it is stored together with what follows. */
    static final Duration STORE_INTERVAL = Duration.ofMillis(500);

    /** The most lines held; with the line that counts dropped ones, storage takes them in one call. */
    static final int CAPACITY = JobConstraints.MAX_LOG_LINES - 1;

    private final JobStorage storage;
    private final JobId jobId;
    private final int attempt;
    private final int run;
    private final Clock clock;
    private final Executor executor;

    /** Held while storing, so batches are stored in the order they were written. */
    private final ReentrantLock storing = new ReentrantLock();

    /** Guards the fields below; never held during a storage call. */
    private final ReentrantLock lock = new ReentrantLock();
    private final ArrayDeque<JobLogLine> lines = new ArrayDeque<>();
    private long dropped;
    private JobProgress progress;
    private boolean storeScheduled;
    private boolean failing;
    private boolean closed;

    JobOutputBuffer(JobStorage storage, Job job, Clock clock, Executor executor) {
        this.storage = storage;
        this.jobId = job.id();
        this.attempt = job.attempt();
        this.run = job.run();
        this.clock = clock;
        this.executor = executor;
    }

    @Override
    public void log(JobLogLevel level, String message) {
        lock.lock();
        try {
            if (!closed) {
                lines.addLast(JobLogLine.of(attempt, clock.instant(), level, message));
                dropOldest();
                scheduleStore();
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void progress(long done, long total) {
        lock.lock();
        try {
            if (!closed) {
                progress = new JobProgress(run, done, total, clock.instant());
                scheduleStore();
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Ends the job's output before its outcome is stored, so whoever sees the outcome sees the whole
     * log. Later writes, from threads the job left running, are ignored. Storage that was failing is
     * not tried here, because the outcome must not wait for it; {@link #finish} tries it once more.
     */
    void close() {
        boolean store;
        lock.lock();
        try {
            closed = true;
            store = !failing;
        } finally {
            lock.unlock();
        }
        if (store) {
            store();
        }
    }

    /** Stores what {@link #close} could not, now that the job's outcome is settled, or gives it up. */
    void finish() {
        if (hasPending() && !store()) {
            LOG.warn("Gave up storing the last log lines and progress of job {} attempt {}", jobId, attempt);
        }
    }

    private boolean hasPending() {
        lock.lock();
        try {
            return !lines.isEmpty() || progress != null;
        } finally {
            lock.unlock();
        }
    }

    /** Stores everything written soon. Called with {@link #lock} held. */
    private void scheduleStore() {
        if (storeScheduled) {
            return;
        }
        try {
            executor.execute(this::storeSoon);
            storeScheduled = true;
        } catch (RejectedExecutionException e) {
            // The server is stopping at once; close() stores what it can.
        }
    }

    private void storeSoon() {
        try {
            Thread.sleep(STORE_INTERVAL);
        } catch (InterruptedException e) {
            // The server is stopping at once; close() stores what it can.
            Thread.currentThread().interrupt();
            return;
        }
        lock.lock();
        try {
            storeScheduled = false;
            if (closed) {
                return;
            }
        } finally {
            lock.unlock();
        }
        if (!store()) {
            lock.lock();
            try {
                if (!closed) {
                    scheduleStore();
                }
            } finally {
                lock.unlock();
            }
        }
    }

    /**
     * Stores everything written so far. What cannot be stored is kept for the next try.
     *
     * @return {@code false} if storage failed
     */
    private boolean store() {
        storing.lock();
        try {
            List<JobLogLine> batch;
            long batchDropped;
            JobProgress reported;
            lock.lock();
            try {
                batch = new ArrayList<>(lines);
                batchDropped = dropped;
                reported = progress;
                lines.clear();
                dropped = 0;
                progress = null;
            } finally {
                lock.unlock();
            }
            boolean logStored = false;
            try {
                if (!batch.isEmpty()) {
                    storage.appendLog(jobId, withDroppedNotice(batch, batchDropped));
                }
                logStored = true;
                if (reported != null) {
                    storage.saveProgress(jobId, reported);
                }
                succeeded();
                return true;
            } catch (JobNotFoundException e) {
                LOG.debug("Job {} is gone; dropping its log lines and progress", jobId, e);
                return true;
            } catch (RuntimeException e) {
                putBack(logStored ? List.of() : batch, logStored ? 0 : batchDropped, reported, e);
                return false;
            }
        } finally {
            storing.unlock();
        }
    }

    private List<JobLogLine> withDroppedNotice(List<JobLogLine> batch, long count) {
        if (count == 0) {
            return batch;
        }
        var all = new ArrayList<JobLogLine>(batch.size() + 1);
        all.add(JobLogLine.of(attempt, batch.getFirst().at(), JobLogLevel.WARN, "[milau] " + count
                + " earlier log lines were dropped: the job wrote them faster than they could be stored"));
        all.addAll(batch);
        return all;
    }

    private void succeeded() {
        lock.lock();
        try {
            failing = false;
        } finally {
            lock.unlock();
        }
    }

    private void putBack(List<JobLogLine> batch, long batchDropped, JobProgress reported, RuntimeException cause) {
        lock.lock();
        try {
            batch.reversed().forEach(lines::addFirst);
            dropped += batchDropped;
            dropOldest();
            if (progress == null) {
                progress = reported;
            }
            if (!failing) {
                failing = true;
                LOG.warn("Could not store the log and progress of job {}; trying again", jobId, cause);
            }
        } finally {
            lock.unlock();
        }
    }

    private void dropOldest() {
        while (lines.size() > CAPACITY) {
            lines.removeFirst();
            dropped++;
        }
    }
}
