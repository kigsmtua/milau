package io.github.kigsmtua.milau.micrometer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.kigsmtua.milau.core.client.JobClient;
import io.github.kigsmtua.milau.core.client.JobContext;
import io.github.kigsmtua.milau.core.client.JobHandlerRegistry;
import io.github.kigsmtua.milau.core.client.JobOptions;
import io.github.kigsmtua.milau.core.client.JobRequest;
import io.github.kigsmtua.milau.core.client.JobType;
import io.github.kigsmtua.milau.core.client.RecurringJobClient;
import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import io.github.kigsmtua.milau.core.server.BackgroundJobServer;
import io.github.kigsmtua.milau.core.server.RetryFilter;
import io.github.kigsmtua.milau.core.storage.ClaimRequest;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.JobStorageException;
import io.github.kigsmtua.milau.core.storage.RecurringJobStorage;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import io.github.kigsmtua.milau.storage.postgres.PostgresJobStorage;
import io.github.kigsmtua.milau.testing.MutableClock;
import io.github.kigsmtua.milau.testing.server.FaultyJobStorage;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

class MilauMetricsTest {

    @JobType("test.work")
    record Work(int failures) implements JobRequest {}

    private static final JobHandlerRegistry HANDLERS = JobHandlerRegistry.builder()
            .register(Work.class, MilauMetricsTest::work)
            .build();

    private final MeterRegistry registry = new SimpleMeterRegistry();

    @Test
    void countsAndTimesJobsAndStorageCallsInMemory() {
        countsAndTimesJobsAndStorageCalls(new InMemoryJobStorage(), registry);
    }

    @Test
    void countsAndTimesJobsAndStorageCallsOnPostgres() {
        try (var postgres = new PostgreSQLContainer("postgres:16-alpine")) {
            postgres.start();
            var config = new HikariConfig();
            config.setJdbcUrl(postgres.getJdbcUrl());
            config.setUsername(postgres.getUsername());
            config.setPassword(postgres.getPassword());
            try (var dataSource = new HikariDataSource(config)) {
                countsAndTimesJobsAndStorageCalls(PostgresJobStorage.builder(dataSource).build(), registry);
            }
        }
    }

    /** Prometheus reserves some name suffixes and refuses two meters whose names become the same. */
    @Test
    void everyMeterHasANameOfItsOwnInPrometheus() {
        var prometheus = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        prometheus.config().onMeterRegistrationFailed((id, reason) -> {
            throw new AssertionError(id + ": " + reason);
        });

        countsAndTimesJobsAndStorageCalls(new InMemoryJobStorage(), prometheus);

        assertThat(prometheus.scrape()).contains(
                "milau_jobs{state=\"succeeded\"}",
                "milau_servers ",
                "milau_jobs_enqueued_total{",
                "milau_jobs_succeeded_total{",
                "milau_jobs_retried_total{",
                "milau_jobs_failed_total{",
                "milau_jobs_processing_seconds_count{",
                "milau_jobs_queue_latency_seconds_count{",
                "milau_storage_operations_seconds_count{",
                "milau_server_jobs_running_jobs ",
                "milau_server_workers ",
                "milau_server_workers_utilization ",
                "milau_server_master ",
                "milau_server_paused ");
    }

    private static void countsAndTimesJobsAndStorageCalls(RecurringJobStorage storage, MeterRegistry registry) {
        var metrics = new MilauMetrics(storage, Duration.ofMillis(50));
        metrics.bindTo(registry);
        RecurringJobStorage measured = metrics.instrument(storage);
        var client = new JobClient(measured);
        try (var server = BackgroundJobServer.builder(measured, HANDLERS)
                .filter(metrics)
                .retryFilter(RetryFilter.exponential(Duration.ofMillis(10), Duration.ofMillis(10)))
                .pollInterval(Duration.ofMillis(20))
                .build()) {
            metrics.monitor(server);
            server.start();

            client.enqueueAll(List.of(new Work(0), new Work(0)));
            client.enqueue(new Work(1));
            client.schedule(Instant.now(), new Work(100), JobOptions.defaults().withMaxRetries(1));

            await(() -> count(registry, "milau.jobs.succeeded") == 3 && count(registry, "milau.jobs.failed") == 1);
            assertThat(count(registry, "milau.jobs.retried")).isEqualTo(2);
            assertThat(count(registry, "milau.jobs.enqueued", "state", "enqueued")).isEqualTo(3);
            assertThat(count(registry, "milau.jobs.enqueued", "state", "scheduled")).isEqualTo(1);
            assertThat(registry.get("milau.jobs.succeeded").tags("queue", "default", "type", "test.work").counter())
                    .isNotNull();
            assertThat(timed(registry, "milau.jobs.processing", "outcome", "success")).isEqualTo(3);
            assertThat(timed(registry, "milau.jobs.processing", "outcome", "failure")).isEqualTo(3);
            assertThat(timed(registry, "milau.jobs.queue.latency", "type", "test.work")).isEqualTo(6);
            assertThat(timed(registry, "milau.storage.operations", "operation", "createAll")).isEqualTo(1);
            assertThat(timed(registry, "milau.storage.operations", "operation", "create")).isEqualTo(2);
            assertThat(timed(registry, "milau.storage.operations", "operation", "complete")).isEqualTo(3);
            await(() -> gauge(registry, "milau.jobs", "state", "succeeded") == 3
                    && gauge(registry, "milau.servers") == 1);
        }
    }

    @Test
    void showsHowBusyItsServersAre() throws Exception {
        var started = new CountDownLatch(3);
        var release = new CountDownLatch(1);
        var handlers = JobHandlerRegistry.builder().register(Work.class, (request, context) -> {
            started.countDown();
            release.await();
        }).build();
        var storage = new InMemoryJobStorage();
        var metrics = new MilauMetrics(storage);
        metrics.bindTo(registry);
        assertThat(registry.find("milau.server.workers").gauge()).as("no server yet").isNull();
        try (var first = server(storage, handlers, "default", 4); var second = server(storage, handlers, "other", 6)) {
            metrics.monitor(first);
            metrics.monitor(second);
            metrics.monitor(second);
            assertThat(gauge(registry, "milau.server.workers")).isEqualTo(10);
            assertThat(gauge(registry, "milau.server.workers.utilization")).isZero();
            first.start();
            second.start();

            new JobClient(storage).enqueueAll(List.of(new Work(0), new Work(0)));
            new JobClient(storage).enqueue(new Work(0), JobOptions.defaults().withQueue("other"));
            assertThat(started.await(20, TimeUnit.SECONDS)).isTrue();

            assertThat(gauge(registry, "milau.server.jobs.running")).isEqualTo(3);
            assertThat(gauge(registry, "milau.server.workers.utilization")).isCloseTo(0.3, within(1e-9));
            assertThat(gauge(registry, "milau.server.master")).isEqualTo(1);
            assertThat(gauge(registry, "milau.server.paused")).isZero();
            second.pause();
            assertThat(gauge(registry, "milau.server.paused")).isEqualTo(1);

            var late = new SimpleMeterRegistry();
            metrics.bindTo(late);
            assertThat(gauge(late, "milau.server.workers")).isEqualTo(10);
            release.countDown(); // before the servers close, which waits for their jobs
        }
    }

    @Test
    void aClosedServerNoLongerCounts() throws Exception {
        var started = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var handlers = JobHandlerRegistry.builder().register(Work.class, (request, context) -> {
            started.countDown();
            release.await();
        }).build();
        var storage = new InMemoryJobStorage();
        var metrics = new MilauMetrics(storage);
        metrics.bindTo(registry);
        var closed = server(storage, handlers, "default", 2);
        metrics.monitor(closed);
        closed.start();
        closed.pause();
        assertThat(gauge(registry, "milau.server.paused")).isEqualTo(1);

        closed.close();

        assertThat(gauge(registry, "milau.server.workers")).isZero();
        assertThat(gauge(registry, "milau.server.workers.utilization")).isZero();
        assertThat(gauge(registry, "milau.server.paused")).isZero();

        try (var replacement = server(storage, handlers, "default", 2)) {
            metrics.monitor(replacement);
            replacement.start();
            new JobClient(storage).enqueueAll(List.of(new Work(0), new Work(0)));
            assertThat(started.await(20, TimeUnit.SECONDS)).isTrue();

            assertThat(gauge(registry, "milau.server.workers")).isEqualTo(2);
            assertThat(gauge(registry, "milau.server.workers.utilization")).isEqualTo(1);
            assertThat(gauge(registry, "milau.server.paused")).isZero();
            release.countDown();
        }
    }

    @Test
    void measuresHowLongAJobWasReadyBeforeItWasClaimed() {
        var clock = new MutableClock(Instant.parse("2026-12-28T09:00:00Z"));
        var storage = new InMemoryJobStorage(clock);
        var metrics = new MilauMetrics(storage);
        metrics.bindTo(registry);
        var client = new JobClient(storage, new JacksonJsonMapper(), clock);

        client.enqueue(new Work(0), JobOptions.defaults().withQueue("now"));
        client.schedule(clock.instant().plusSeconds(60), new Work(0), JobOptions.defaults().withQueue("later"));
        client.schedule(clock.instant().minusSeconds(3600), new Work(0), JobOptions.defaults().withQueue("past"));
        clock.advance(Duration.ofSeconds(90));

        assertThat(latency(metrics, storage, "now")).isEqualTo(90);
        assertThat(latency(metrics, storage, "later")).as("from when it was due").isEqualTo(30);
        assertThat(latency(metrics, storage, "past")).as("from when it was created").isEqualTo(90);
    }

    @Test
    void aJobTakenOverFromALostLeaseDidNotWaitInTheQueue() {
        var clock = new MutableClock(Instant.parse("2026-12-28T09:00:00Z"));
        var storage = new InMemoryJobStorage(clock);
        var metrics = new MilauMetrics(storage);
        metrics.bindTo(registry);
        new JobClient(storage, new JacksonJsonMapper(), clock).enqueue(new Work(0));
        var claim = new ClaimRequest("default", "worker", 1, Duration.ofSeconds(30));
        assertThat(storage.claim(claim)).hasSize(1);
        clock.advance(Duration.ofSeconds(60));

        metrics.beforeRun(storage.claim(claim).getFirst());

        assertThat(registry.find("milau.jobs.queue.latency").timer()).isNull();
    }

    private double latency(MilauMetrics metrics, JobStorage storage, String queue) {
        Job job = storage.claim(new ClaimRequest(
                queue, "worker", 1, Duration.ofSeconds(30))).getFirst();
        metrics.beforeRun(job);
        metrics.afterRun(job, null);
        return registry.get("milau.jobs.queue.latency").tag("queue", queue).timer().totalTime(TimeUnit.SECONDS);
    }

    @Test
    void tellsRefusedStorageCallsFromErrors() {
        var faulty = new FaultyJobStorage(new InMemoryJobStorage());
        var metrics = new MilauMetrics(faulty);
        metrics.bindTo(registry);
        JobStorage measured = metrics.instrument(faulty);
        assertThat(measured).isNotInstanceOf(RecurringJobStorage.class);
        var client = new JobClient(measured);
        Job job = measured.find(client.enqueue(new Work(0))).orElseThrow();

        assertThatThrownBy(() -> measured.complete(job)).isInstanceOf(IllegalStateException.class);
        faulty.down();
        assertThatThrownBy(() -> client.enqueue(new Work(0))).isInstanceOf(JobStorageException.class);

        assertThat(registry.get("milau.storage.operations")
                .tags("operation", "complete", "outcome", "refused").timer().count()).isEqualTo(1);
        assertThat(registry.get("milau.storage.operations")
                .tags("operation", "create", "outcome", "error").timer().count()).isEqualTo(1);
        assertThat(count(registry, "milau.jobs.enqueued")).isEqualTo(1);
        assertThat(count(registry, "milau.jobs.succeeded")).isZero();
    }

    @Test
    void countsTheRunsOfRecurringJobsButNotJobsAPersonMoves() {
        var clock = new MutableClock(Instant.parse("2026-12-28T09:00:00Z"));
        var storage = new InMemoryJobStorage(clock);
        var metrics = new MilauMetrics(storage);
        metrics.bindTo(registry);
        JobStorage measured = metrics.instrument((JobStorage) storage);
        assertThat(measured).isInstanceOf(RecurringJobStorage.class);
        var recurring = new RecurringJobClient((RecurringJobStorage) measured);
        recurring.createOrUpdate("every-second", Schedule.every(Duration.ofSeconds(1)), new Work(0));

        Job run = measured.find(recurring.trigger("every-second")).orElseThrow();
        assertThat(count(registry, "milau.jobs.enqueued")).isEqualTo(1);

        measured.reschedule(run, clock.instant().plusSeconds(5), "moved by hand");
        assertThat(count(registry, "milau.jobs.retried")).isZero();
        assertThat(count(registry, "milau.jobs.enqueued")).isEqualTo(1);
    }

    private static BackgroundJobServer server(
            JobStorage storage, JobHandlerRegistry handlers, String queue, int workers) {
        return BackgroundJobServer.builder(storage, handlers)
                .queues(queue)
                .workerCount(workers)
                .pollInterval(Duration.ofMillis(20))
                .build();
    }

    private static void work(Work request, JobContext context) {
        if (context.attempt() <= request.failures()) {
            throw new IllegalStateException("asked to fail");
        }
    }

    private static double count(MeterRegistry registry, String name, String... tags) {
        return registry.find(name).tags(tags).counters().stream().mapToDouble(Counter::count).sum();
    }

    private static long timed(MeterRegistry registry, String name, String... tags) {
        return registry.find(name).tags(tags).timers().stream().mapToLong(Timer::count).sum();
    }

    private static double gauge(MeterRegistry registry, String name, String... tags) {
        Gauge gauge = registry.get(name).tags(tags).gauge();
        return gauge.value();
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("condition not met within 20 seconds");
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }
}
