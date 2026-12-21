package io.github.kigsmtua.milau.spring.boot.actuate;

import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The job counts by state and the server count, read from storage at most once per refresh interval,
 * for gauges. A gauge never waits for storage: a read older than the interval starts a refresh on a
 * virtual thread and the gauge reports the previous read meanwhile (NaN before the first). The refresh
 * counts each state on a virtual thread of its own, so it takes as long as the slowest count.
 */
final class StorageCounts {

    private static final Logger LOG = LoggerFactory.getLogger(StorageCounts.class);

    /** One read of storage. */
    private record Snapshot(long readAtNanos, Map<JobState, Long> jobs, int servers) {
    }

    private final JobStorage storage;
    private final long refreshNanos;
    private final LongSupplier nanoTime;
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private volatile Snapshot snapshot;

    StorageCounts(JobStorage storage, Duration refreshInterval) {
        this(storage, refreshInterval, System::nanoTime);
    }

    StorageCounts(JobStorage storage, Duration refreshInterval, LongSupplier nanoTime) {
        this.storage = Objects.requireNonNull(storage, "storage");
        this.refreshNanos = refreshInterval.toNanos();
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
    }

    double jobs(JobState state) {
        Snapshot current = current();
        return current == null ? Double.NaN : current.jobs().get(state);
    }

    double servers() {
        Snapshot current = current();
        return current == null ? Double.NaN : current.servers();
    }

    private Snapshot current() {
        Snapshot current = snapshot;
        if ((current == null || nanoTime.getAsLong() - current.readAtNanos() >= refreshNanos)
                && refreshing.compareAndSet(false, true)) {
            Thread.ofVirtual().name("milau-metrics-refresh").start(this::refresh);
        }
        return current;
    }

    private void refresh() {
        try {
            long readAt = nanoTime.getAsLong();
            var jobs = new EnumMap<JobState, Long>(JobState.class);
            int servers;
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var counts = new EnumMap<JobState, Future<Long>>(JobState.class);
                for (JobState state : JobState.values()) {
                    counts.put(state, executor.submit(() -> storage.findByState(state, PageRequest.first(1)).total()));
                }
                Future<Integer> serverCount = executor.submit(() -> storage.findServers().size());
                for (var count : counts.entrySet()) {
                    jobs.put(count.getKey(), count.getValue().get());
                }
                servers = serverCount.get();
            }
            snapshot = new Snapshot(readAt, Map.copyOf(jobs), servers);
        } catch (ExecutionException | RuntimeException e) {
            LOG.debug("Milau could not read job counts from storage; the metrics keep the previous counts", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            refreshing.set(false);
        }
    }
}
