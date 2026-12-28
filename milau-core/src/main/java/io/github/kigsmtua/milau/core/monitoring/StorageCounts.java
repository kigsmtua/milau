package io.github.kigsmtua.milau.core.monitoring;

import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The job counts by state and the server count, read from storage at most once per refresh interval,
 * for gauges. {@link #latest()} never waits for storage: when the last read is older than the interval
 * it starts a refresh on a virtual thread and returns the previous read meanwhile. The refresh counts
 * each state on a virtual thread of its own, so it takes as long as the slowest count. While storage
 * does not answer, the previous counts stay. Thread-safe.
 */
public final class StorageCounts {

    /** How old the counts may get unless told otherwise. */
    public static final Duration DEFAULT_REFRESH_INTERVAL = Duration.ofSeconds(15);

    private static final Logger LOG = LoggerFactory.getLogger(StorageCounts.class);

    /**
     * One read of storage.
     *
     * @param jobs how many jobs are in each state; every state has an entry
     * @param servers how many background job servers are registered
     */
    public record Snapshot(Map<JobState, Long> jobs, int servers) {

        /** Copies the map. */
        public Snapshot {
            jobs = Map.copyOf(jobs);
        }
    }

    private record Read(long atNanos, Snapshot snapshot) {}

    private final JobStorage storage;
    private final long refreshNanos;
    private final LongSupplier nanoTime;
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private volatile Read last;

    /**
     * Creates the counts. Nothing is read until the first {@link #latest()}.
     *
     * @param storage where jobs and servers are counted
     * @param refreshInterval how old the counts may get; not negative
     */
    public StorageCounts(JobStorage storage, Duration refreshInterval) {
        this(storage, refreshInterval, System::nanoTime);
    }

    StorageCounts(JobStorage storage, Duration refreshInterval, LongSupplier nanoTime) {
        this.storage = Objects.requireNonNull(storage, "storage");
        if (refreshInterval.isNegative()) {
            throw new IllegalArgumentException("refreshInterval must not be negative: " + refreshInterval);
        }
        this.refreshNanos = refreshInterval.toNanos();
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
    }

    /**
     * Returns the latest counts, and starts reading new ones if they are too old.
     *
     * @return the counts, or empty before the first read has finished
     */
    public Optional<Snapshot> latest() {
        Read current = last;
        if ((current == null || nanoTime.getAsLong() - current.atNanos() >= refreshNanos)
                && refreshing.compareAndSet(false, true)) {
            Thread.ofVirtual().name("milau-counts-refresh").start(this::refresh);
        }
        return Optional.ofNullable(current).map(Read::snapshot);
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
            last = new Read(readAt, new Snapshot(jobs, servers));
        } catch (ExecutionException | RuntimeException e) {
            LOG.debug("Milau could not read job counts from storage; keeping the previous counts", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            refreshing.set(false);
        }
    }
}
