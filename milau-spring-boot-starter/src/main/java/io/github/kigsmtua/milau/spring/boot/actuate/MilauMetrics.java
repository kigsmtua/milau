package io.github.kigsmtua.milau.spring.boot.actuate;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.server.BackgroundJobServer;
import io.github.kigsmtua.milau.core.server.JobFilter;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.springframework.core.Ordered;

/**
 * Milau's Micrometer metrics. Spring Boot binds it to every meter registry, and the background job
 * server runs it as a {@link JobFilter}, first, to time every job.
 *
 * <table>
 *   <caption>Meters</caption>
 *   <tr><th>Name</th><th>Type</th><th>Tags</th><th>What</th></tr>
 *   <tr><td>{@code milau.jobs}</td><td>gauge</td><td>{@code state}</td>
 *       <td>Jobs in storage in each state, from every server; read at most once per
 *       {@code milau.metrics.refresh-interval}.</td></tr>
 *   <tr><td>{@code milau.servers}</td><td>gauge</td><td></td>
 *       <td>Background job servers registered in storage.</td></tr>
 *   <tr><td>{@code milau.jobs.processing}</td><td>timer</td><td>{@code queue}, {@code type},
 *       {@code outcome}</td>
 *       <td>How long this application's server took to run each job: its filters and its handler.
 *       {@code outcome} is {@code success} or {@code failure}.</td></tr>
 *   <tr><td>{@code milau.server.jobs.running}</td><td>gauge</td><td></td>
 *       <td>Jobs this application's server is running now.</td></tr>
 *   <tr><td>{@code milau.server.master}</td><td>gauge</td><td></td>
 *       <td>1 while this application's server is the master, else 0.</td></tr>
 * </table>
 *
 * <p>The last two exist only when the application runs a server.
 */
public final class MilauMetrics implements MeterBinder, JobFilter, Ordered {

    private final StorageCounts counts;
    private final Supplier<BackgroundJobServer> server;
    private final List<MeterRegistry> registries = new CopyOnWriteArrayList<>();
    private final ConcurrentHashMap<JobId, Long> startedAt = new ConcurrentHashMap<>();

    /**
     * Creates the metrics.
     *
     * @param storage where jobs and servers are counted
     * @param server this application's background job server, or {@code null} if it runs none;
     *     asked once, when the metrics are bound
     * @param refreshInterval how old the counts read from storage may get
     */
    public MilauMetrics(JobStorage storage, Supplier<BackgroundJobServer> server, Duration refreshInterval) {
        this.counts = new StorageCounts(storage, refreshInterval);
        this.server = Objects.requireNonNull(server, "server");
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        for (JobState state : JobState.values()) {
            Gauge.builder("milau.jobs", counts, c -> c.jobs(state))
                    .tag("state", state.name().toLowerCase(Locale.ROOT))
                    .description("Jobs in storage, by state")
                    .baseUnit("jobs")
                    .register(registry);
        }
        Gauge.builder("milau.servers", counts, StorageCounts::servers)
                .description("Background job servers registered in storage")
                .baseUnit("servers")
                .register(registry);
        BackgroundJobServer local = server.get();
        if (local != null) {
            Gauge.builder("milau.server.jobs.running", local, BackgroundJobServer::runningJobCount)
                    .description("Jobs this application's background job server is running")
                    .baseUnit("jobs")
                    .register(registry);
            Gauge.builder("milau.server.master", local, s -> s.isMaster() ? 1 : 0)
                    .description("1 while this application's background job server is the master")
                    .register(registry);
        }
        registries.add(registry);
    }

    @Override
    public void beforeRun(Job job) {
        startedAt.put(job.id(), System.nanoTime());
    }

    @Override
    public void afterRun(Job job, Throwable failure) {
        Long started = startedAt.remove(job.id());
        if (started == null) {
            return; // a filter before this one failed the attempt before it was timed
        }
        long nanos = System.nanoTime() - started;
        String outcome = failure == null ? "success" : "failure";
        for (MeterRegistry registry : registries) {
            Timer.builder("milau.jobs.processing")
                    .tag("queue", job.queue())
                    .tag("type", job.type())
                    .tag("outcome", outcome)
                    .description("Time this application's background job server took to run a job")
                    .register(registry)
                    .record(nanos, TimeUnit.NANOSECONDS);
        }
    }

    /**
     * Runs first among the job filters, so the timer covers the others.
     *
     * @return the highest precedence
     */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
