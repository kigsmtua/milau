package io.github.kigsmtua.milau.dashboard;

import io.github.kigsmtua.milau.dashboard.api.Overview;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads the overview once per interval while anyone listens, and hands every change to the
 * listeners. However many browsers have the dashboard open, storage is read once per interval, by one
 * virtual thread; while nobody listens it is not read at all.
 *
 * <p>Each listener is a virtual thread of the HTTP server that waits in {@link #awaitAfter} for an
 * overview newer than the one it last sent.
 */
final class LiveUpdates implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(LiveUpdates.class);

    /** An overview and its place in the sequence of changes. */
    record Update(long sequence, Overview overview) {
    }

    private final Supplier<Overview> source;
    private final Duration interval;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition changed = lock.newCondition();
    private final Condition listening = lock.newCondition();
    private final Thread poller;

    // Guarded by lock.
    private int listeners;
    private Update latest;
    private boolean closed;

    LiveUpdates(Supplier<Overview> source, Duration interval) {
        this.source = Objects.requireNonNull(source, "source");
        this.interval = Objects.requireNonNull(interval, "interval");
        this.poller = Thread.ofVirtual().name("milau-dashboard-live-updates").unstarted(this::poll);
    }

    /** How often the overview is read. */
    Duration interval() {
        return interval;
    }

    void start() {
        poller.start();
    }

    /**
     * Registers a listener, so the overview is read while it listens.
     *
     * @return the sequence of the latest update so far, or {@code -1} for none: the listener waits
     *     for updates after it
     */
    long listen() {
        lock.lock();
        try {
            listeners++;
            listening.signalAll();
            return latest == null ? -1 : latest.sequence();
        } finally {
            lock.unlock();
        }
    }

    /** Unregisters a listener. */
    void stopListening() {
        lock.lock();
        try {
            listeners--;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Waits for an overview newer than {@code sequence}.
     *
     * @param sequence the sequence of the last update the listener knows of
     * @param timeout how long to wait
     * @return the newer update, or {@code null} if none came within the timeout or the updates closed
     * @throws InterruptedException if the listener's thread is interrupted
     */
    Update awaitAfter(long sequence, Duration timeout) throws InterruptedException {
        long nanos = timeout.toNanos();
        lock.lock();
        try {
            while (!closed && (latest == null || latest.sequence() <= sequence)) {
                if (nanos <= 0) {
                    return null;
                }
                nanos = changed.awaitNanos(nanos);
            }
            return closed ? null : latest;
        } finally {
            lock.unlock();
        }
    }

    boolean isClosed() {
        lock.lock();
        try {
            return closed;
        } finally {
            lock.unlock();
        }
    }

    /** Stops reading the overview and releases every waiting listener. */
    @Override
    public void close() {
        lock.lock();
        try {
            closed = true;
            changed.signalAll();
            listening.signalAll();
        } finally {
            lock.unlock();
        }
        poller.interrupt();
        try {
            poller.join(Duration.ofSeconds(5));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void poll() {
        try {
            while (awaitListeners()) {
                publish();
                Thread.sleep(interval);
            }
        } catch (InterruptedException e) {
            // Closed.
        }
    }

    /** Waits until someone listens; returns {@code false} once closed. */
    private boolean awaitListeners() throws InterruptedException {
        lock.lock();
        try {
            while (!closed && listeners == 0) {
                listening.await();
            }
            return !closed;
        } finally {
            lock.unlock();
        }
    }

    private void publish() {
        Overview overview;
        try {
            overview = source.get();
        } catch (RuntimeException e) {
            LOG.warn("Milau dashboard could not read the overview for live updates; trying again in {}",
                    interval, e);
            return;
        }
        lock.lock();
        try {
            if (latest == null || !overview.sameCountsAs(latest.overview())) {
                latest = new Update(latest == null ? 0 : latest.sequence() + 1, overview);
                changed.signalAll();
            }
        } finally {
            lock.unlock();
        }
    }
}
