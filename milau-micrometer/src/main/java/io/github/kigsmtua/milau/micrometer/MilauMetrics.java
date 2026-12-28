package io.github.kigsmtua.milau.micrometer;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.job.StateChange;
import io.github.kigsmtua.milau.core.monitoring.StorageCounts;
import io.github.kigsmtua.milau.core.server.BackgroundJobServer;
import io.github.kigsmtua.milau.core.server.JobFilter;
import io.github.kigsmtua.milau.core.server.ServerState;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.RecurringJobStorage;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.ToDoubleFunction;

/**
 * Milau's Micrometer metrics.
 *
 * <pre>{@code
 * MilauMetrics metrics = new MilauMetrics(storage);
 * metrics.bindTo(registry);
 *
 * JobStorage measured = metrics.instrument(storage);     // counts jobs, times storage calls
 * JobClient jobs = new JobClient(measured);
 * BackgroundJobServer server = BackgroundJobServer.builder(measured, handlers)
 *         .filter(metrics)                               // times jobs
 *         .build();
 * metrics.monitor(server);                               // the server's gauges
 * server.start();
 * }</pre>
 *
 * <p>Each step adds its own meters, so leave out what you do not need:
 *
 * <table>
 *   <caption>Meters</caption>
 *   <tr><th>Name</th><th>Type</th><th>Tags</th><th>Needs</th><th>What</th></tr>
 *   <tr><td>{@code milau.jobs}</td><td>gauge</td><td>{@code state}</td><td></td>
 *       <td>Jobs in storage in each state, from every server.</td></tr>
 *   <tr><td>{@code milau.servers}</td><td>gauge</td><td></td><td></td>
 *       <td>Background job servers registered in storage.</td></tr>
 *   <tr><td>{@code milau.jobs.enqueued}</td><td>counter</td>
 *       <td>{@code queue}, {@code type}, {@code state}</td><td>{@link #instrument(JobStorage)}</td>
 *       <td>Jobs created; {@code state} is {@code enqueued} or {@code scheduled}.</td></tr>
 *   <tr><td>{@code milau.jobs.succeeded}</td><td>counter</td><td>{@code queue}, {@code type}</td>
 *       <td>{@link #instrument(JobStorage)}</td><td>Jobs completed.</td></tr>
 *   <tr><td>{@code milau.jobs.retried}</td><td>counter</td><td>{@code queue}, {@code type}</td>
 *       <td>{@link #instrument(JobStorage)}</td><td>Failed attempts scheduled for a retry.</td></tr>
 *   <tr><td>{@code milau.jobs.failed}</td><td>counter</td><td>{@code queue}, {@code type}</td>
 *       <td>{@link #instrument(JobStorage)}</td><td>Jobs moved to FAILED.</td></tr>
 *   <tr><td>{@code milau.storage.operations}</td><td>timer</td>
 *       <td>{@code operation}, {@code outcome}</td><td>{@link #instrument(JobStorage)}</td>
 *       <td>Storage calls. {@code operation} is the method of the storage SPI. {@code outcome} is
 *       {@code success}, {@code refused} when storage answered and declined, such as on a version
 *       conflict, or {@code error}.</td></tr>
 *   <tr><td>{@code milau.jobs.processing}</td><td>timer</td>
 *       <td>{@code queue}, {@code type}, {@code outcome}</td><td>the filter</td>
 *       <td>How long each run took: the filters after this one and the handler. {@code outcome} is
 *       {@code success} or {@code failure}.</td></tr>
 *   <tr><td>{@code milau.jobs.queue.latency}</td><td>timer</td><td>{@code queue}, {@code type}</td>
 *       <td>the filter</td><td>How long each job was ready to run before it was claimed.</td></tr>
 *   <tr><td>{@code milau.server.jobs.running}</td><td>gauge</td><td></td><td>{@link #monitor}</td>
 *       <td>Jobs running now.</td></tr>
 *   <tr><td>{@code milau.server.workers}</td><td>gauge</td><td></td><td>{@link #monitor}</td>
 *       <td>Jobs that can run at once.</td></tr>
 *   <tr><td>{@code milau.server.workers.utilization}</td><td>gauge</td><td></td><td>{@link #monitor}</td>
 *       <td>Running jobs as a share of the workers, from 0 to 1.</td></tr>
 *   <tr><td>{@code milau.server.master}</td><td>gauge</td><td></td><td>{@link #monitor}</td>
 *       <td>1 while this application's server is the master, else 0.</td></tr>
 *   <tr><td>{@code milau.server.paused}</td><td>gauge</td><td></td><td>{@link #monitor}</td>
 *       <td>1 while this application's server is paused, else 0.</td></tr>
 * </table>
 *
 * <p>The server gauges cover every monitored server of the application together: the counts are sums,
 * and {@code master} and {@code paused} are 1 if any server is. A closed server no longer counts.
 *
 * <p>Events are recorded in the registries bound at the time, so bind a registry before jobs run.
 * Thread-safe.
 */
public final class MilauMetrics implements MeterBinder, JobFilter {

    private final StorageCounts counts;
    private final List<BackgroundJobServer> servers = new CopyOnWriteArrayList<>();
    private final List<MeterRegistry> registries = new CopyOnWriteArrayList<>();
    private final List<Meters> meters = new CopyOnWriteArrayList<>();
    private final ReentrantLock bindLock = new ReentrantLock();

    /** When the job on this worker thread started; the server calls both hooks on that thread. */
    private final ThreadLocal<Long> startedAt = new ThreadLocal<>();

    /**
     * Creates the metrics, with counts read from storage at most every
     * {@link StorageCounts#DEFAULT_REFRESH_INTERVAL 15 seconds}.
     *
     * @param storage where jobs and servers are counted
     */
    public MilauMetrics(JobStorage storage) {
        this(storage, StorageCounts.DEFAULT_REFRESH_INTERVAL);
    }

    /**
     * Creates the metrics.
     *
     * @param storage where jobs and servers are counted
     * @param refreshInterval how old the counts read from storage may get
     */
    public MilauMetrics(JobStorage storage, Duration refreshInterval) {
        this.counts = new StorageCounts(storage, refreshInterval);
    }

    /**
     * Returns a storage that passes every call to {@code storage}, times it, and counts the jobs it
     * creates, completes, retries and fails. Give it to the clients and servers to measure. It is a
     * {@link RecurringJobStorage} if {@code storage} is one.
     *
     * @param storage the storage to measure
     * @return the measured storage
     */
    public JobStorage instrument(JobStorage storage) {
        return storage instanceof RecurringJobStorage recurring
                ? instrument(recurring)
                : new MeteredJobStorage<>(storage, this);
    }

    /**
     * Returns a storage that measures {@code storage}, as {@link #instrument(JobStorage)} does.
     *
     * @param storage the storage to measure
     * @return the measured storage
     */
    public RecurringJobStorage instrument(RecurringJobStorage storage) {
        return new MeteredRecurringJobStorage(storage, this);
    }

    /**
     * Adds a server of this application to the {@code milau.server.*} gauges. Before or after
     * {@link #bindTo}.
     *
     * @param server the server
     */
    public void monitor(BackgroundJobServer server) {
        Objects.requireNonNull(server, "server");
        bindLock.lock();
        try {
            if (servers.contains(server)) {
                return;
            }
            boolean first = servers.isEmpty();
            servers.removeIf(MilauMetrics::isStopped);
            servers.add(server);
            if (first) {
                registries.forEach(this::registerServerGauges);
            }
        } finally {
            bindLock.unlock();
        }
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        bindLock.lock();
        try {
            for (JobState state : JobState.values()) {
                Gauge.builder("milau.jobs", counts,
                                c -> c.latest().map(s -> s.jobs().get(state).doubleValue()).orElse(Double.NaN))
                        .tag("state", state.name().toLowerCase(Locale.ROOT))
                        .description("Jobs in storage, by state")
                        .baseUnit("jobs")
                        .strongReference(true)
                        .register(registry);
            }
            Gauge.builder("milau.servers", counts,
                            c -> c.latest().map(s -> (double) s.servers()).orElse(Double.NaN))
                    .description("Background job servers registered in storage")
                    .baseUnit("servers")
                    .strongReference(true)
                    .register(registry);
            if (!servers.isEmpty()) {
                registerServerGauges(registry);
            }
            registries.add(registry);
            meters.add(new Meters(registry));
        } finally {
            bindLock.unlock();
        }
    }

    private void registerServerGauges(MeterRegistry registry) {
        serverGauge("milau.server.jobs.running", "Jobs this application's background job server is running",
                MilauMetrics::running).baseUnit("jobs").register(registry);
        serverGauge("milau.server.workers", "Jobs this application's background job server can run at once",
                MilauMetrics::workers).baseUnit("workers").register(registry);
        serverGauge("milau.server.workers.utilization", "Running jobs as a share of the workers, from 0 to 1",
                all -> all.isEmpty() ? 0 : running(all) / workers(all)).register(registry);
        serverGauge("milau.server.master", "1 while this application's background job server is the master",
                all -> all.stream().anyMatch(BackgroundJobServer::isMaster) ? 1 : 0).register(registry);
        serverGauge("milau.server.paused", "1 while this application's background job server is paused",
                all -> all.stream().anyMatch(BackgroundJobServer::isPaused) ? 1 : 0).register(registry);
    }

    private Gauge.Builder<List<BackgroundJobServer>> serverGauge(
            String name, String description, ToDoubleFunction<List<BackgroundJobServer>> value) {
        return Gauge.builder(name, servers,
                        all -> value.applyAsDouble(all.stream().filter(server -> !isStopped(server)).toList()))
                .description(description)
                .strongReference(true);
    }

    private static boolean isStopped(BackgroundJobServer server) {
        return server.state() == ServerState.STOPPED;
    }

    private static double running(List<BackgroundJobServer> servers) {
        return servers.stream().mapToInt(BackgroundJobServer::runningJobCount).sum();
    }

    private static double workers(List<BackgroundJobServer> servers) {
        return servers.stream().mapToInt(server -> server.info().workerCount()).sum();
    }

    /** Records one event in every bound registry. */
    void record(Consumer<Meters> event) {
        meters.forEach(event);
    }

    @Override
    public void beforeRun(Job job) {
        Duration waited = queueLatency(job);
        if (waited != null) {
            record(m -> m.waited(job, waited));
        }
        startedAt.set(System.nanoTime());
    }

    @Override
    public void afterRun(Job job, Throwable failure) {
        Long started = startedAt.get();
        if (started == null) {
            return; // a filter before this one failed the attempt before it was timed
        }
        startedAt.remove();
        Duration time = Duration.ofNanos(System.nanoTime() - started);
        record(m -> m.processed(job, failure == null, time));
    }

    /**
     * How long the job was ready before the claim that runs it, or {@code null} if it did not wait in
     * the queue because the claim took it over from a server that lost its lease. Never negative: the
     * two times may come from the clocks of two nodes.
     */
    private static Duration queueLatency(Job job) {
        List<StateChange> history = job.history();
        int size = history.size();
        if (size < 2 || !(history.getLast() instanceof StateChange.Processing claimed)
                || !(history.get(size - 2) instanceof StateChange.Enqueued enqueued)) {
            return null;
        }
        Instant ready = enqueued.at();
        if (size > 2 && ready.equals(claimed.at())) {
            // Job.claim itself moves a due or orphaned job to ENQUEUED first; look at what it was before.
            switch (history.get(size - 3)) {
                case StateChange.Scheduled due -> ready =
                        due.scheduledAt().isAfter(due.at()) ? due.scheduledAt() : due.at();
                case StateChange.Processing _ -> {
                    return null;
                }
                default -> { }
            }
        }
        Duration waited = Duration.between(ready, claimed.at());
        return waited.isNegative() ? Duration.ZERO : waited;
    }
}
