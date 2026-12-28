package io.github.kigsmtua.milau.opentelemetry;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.kigsmtua.milau.core.client.JobClient;
import io.github.kigsmtua.milau.core.client.JobHandlerRegistry;
import io.github.kigsmtua.milau.core.client.JobOptions;
import io.github.kigsmtua.milau.core.client.JobRequest;
import io.github.kigsmtua.milau.core.client.JobType;
import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.server.BackgroundJobServer;
import io.github.kigsmtua.milau.core.server.JobFilter;
import io.github.kigsmtua.milau.core.server.RetryFilter;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import io.github.kigsmtua.milau.storage.postgres.PostgresJobStorage;
import io.opentelemetry.api.baggage.Baggage;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanId;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.testing.junit5.OpenTelemetryExtension;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.testcontainers.postgresql.PostgreSQLContainer;

class MilauTracingTest {

    @JobType("test.work")
    record Work(int failures) implements JobRequest {}

    @RegisterExtension
    static final OpenTelemetryExtension OTEL = OpenTelemetryExtension.create();

    private final MilauTracing tracing = MilauTracing.create(OTEL.getOpenTelemetry());
    private final InMemoryJobStorage storage = new InMemoryJobStorage();

    /** The span that was current each time the handler ran. */
    private final ConcurrentLinkedQueue<String> currentInHandler = new ConcurrentLinkedQueue<>();

    /** The baggage entry {@code tenant} each time the handler ran. */
    private final ConcurrentLinkedQueue<String> tenantInHandler = new ConcurrentLinkedQueue<>();

    @Test
    void aJobRunsInTheTraceThatCreatedIt() {
        aJobRunsInTheTraceThatCreatedIt(storage);
    }

    @Test
    void aJobRunsInTheTraceThatCreatedItThroughPostgres() {
        try (var postgres = new PostgreSQLContainer("postgres:16-alpine")) {
            postgres.start();
            var config = new HikariConfig();
            config.setJdbcUrl(postgres.getJdbcUrl());
            config.setUsername(postgres.getUsername());
            config.setPassword(postgres.getPassword());
            try (var dataSource = new HikariDataSource(config)) {
                aJobRunsInTheTraceThatCreatedIt(PostgresJobStorage.builder(dataSource).build());
            }
        }
    }

    private void aJobRunsInTheTraceThatCreatedIt(JobStorage jobs) {
        Span request = OTEL.getOpenTelemetry().getTracer("test").spanBuilder("GET /signup").startSpan();
        JobId id;
        try (var _ = request.makeCurrent()) {
            id = new JobClient(jobs).withFilter(tracing)
                    .enqueue(new Work(0), JobOptions.defaults().withQueue("emails").withName("Welcome 42"));
        } finally {
            request.end();
        }
        Map<String, String> metadata = jobs.find(id).orElseThrow().metadata();
        assertThat(metadata).containsOnlyKeys("traceparent");
        assertThat(metadata.get("traceparent")).startsWith(
                "00-" + request.getSpanContext().getTraceId() + "-" + request.getSpanContext().getSpanId() + "-");

        try (var _ = server(jobs, tracing).start()) {
            await(() -> jobSpans().size() == 1);
        }

        SpanData span = jobSpans().getFirst();
        assertThat(span.getName()).isEqualTo("process test.work");
        assertThat(span.getKind()).isEqualTo(SpanKind.CONSUMER);
        assertThat(span.getTraceId()).isEqualTo(request.getSpanContext().getTraceId());
        assertThat(span.getParentSpanId()).isEqualTo(request.getSpanContext().getSpanId());
        assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.UNSET);
        assertThat(text(span, "messaging.system")).isEqualTo("milau");
        assertThat(text(span, "messaging.destination.name")).isEqualTo("emails");
        assertThat(text(span, "messaging.message.id")).isEqualTo(id.toString());
        assertThat(text(span, "milau.job.type")).isEqualTo("test.work");
        assertThat(text(span, "milau.job.name")).isEqualTo("Welcome 42");
        assertThat(currentInHandler).containsExactly(span.getSpanId());
    }

    @Test
    void everyAttemptGetsASpanAndAFailedOneRecordsTheException() {
        Span request = OTEL.getOpenTelemetry().getTracer("test").spanBuilder("request").startSpan();
        try (var _ = request.makeCurrent()) {
            new JobClient(storage).withFilter(tracing).enqueue(new Work(1));
        }
        request.end();

        try (var _ = server(storage, tracing).start()) {
            await(() -> jobSpans().size() == 2);
        }

        assertThat(jobSpans()).allSatisfy(span ->
                assertThat(span.getParentSpanId()).isEqualTo(request.getSpanContext().getSpanId()));
        SpanData failed = attempt(1);
        assertThat(failed.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(text(failed, "error.type")).isEqualTo("java.lang.IllegalStateException");
        assertThat(failed.getEvents()).extracting("name").containsExactly("exception");
        assertThat(attempt(2).getStatus().getStatusCode()).isEqualTo(StatusCode.UNSET);
    }

    @Test
    void aJobCreatedOutsideATraceStartsItsOwn() {
        JobId id = new JobClient(storage).withFilter(tracing).enqueue(new Work(0));
        assertThat(storage.find(id).orElseThrow().metadata()).isEmpty();

        try (var _ = server(storage, tracing).start()) {
            await(() -> jobSpans().size() == 1);
        }

        assertThat(jobSpans().getFirst().getParentSpanId()).isEqualTo(SpanId.getInvalid());
    }

    @Test
    void aBadTraceparentIsIgnored() {
        new JobClient(storage).enqueue(new Work(0), JobOptions.defaults().withMetadata("traceparent", "nonsense"));

        try (var _ = server(storage, tracing).start()) {
            await(() -> jobSpans().size() == 1);
        }

        assertThat(jobSpans().getFirst().getParentSpanId()).isEqualTo(SpanId.getInvalid());
    }

    @Test
    void aLambdaJobsSpanIsNamedAfterItsMethod() {
        new JobClient(storage).withFilter(tracing)
                .enqueue(() -> greet(42), JobOptions.defaults().withName("Greet user 42"));

        try (var _ = server(storage, tracing).start()) {
            await(() -> jobSpans().size() == 1);
        }

        assertThat(jobSpans().getFirst().getName()).isEqualTo("process MilauTracingTest.greet");
    }

    @Test
    void keepsTheCallersOwnTraceparentAndLeavesOutWhatDoesNotFit() {
        Span request = OTEL.getOpenTelemetry().getTracer("test").spanBuilder("request").startSpan();
        try (var _ = request.makeCurrent()) {
            var own = JobOptions.defaults().withMetadata("traceparent", "mine");
            assertThat(tracing.beforeCreate("t", own)).isSameAs(own);

            var full = new HashMap<String, String>();
            for (int i = 0; i < 64; i++) {
                full.put("key-" + i, "value");
            }
            var noRoom = JobOptions.defaults().withMetadata(full);
            assertThat(tracing.beforeCreate("t", noRoom)).isSameAs(noRoom);
        }
        request.end();

        Context tooMuch = Context.current().with(Baggage.builder().put("tenant", "x".repeat(5000)).build());
        try (var _ = tooMuch.makeCurrent()) {
            var options = JobOptions.defaults();
            assertThat(tracing.withBaggage().beforeCreate("t", options)).isSameAs(options);
        }
    }

    @Test
    void carriesBaggageOnlyWhenAsked() {
        MilauTracing withBaggage = tracing.withBaggage();
        try (var _ = Baggage.builder().put("tenant", "acme").build().makeCurrent()) {
            var plain = JobOptions.defaults();
            assertThat(tracing.beforeCreate("t", plain)).isSameAs(plain);
            new JobClient(storage).withFilter(withBaggage).enqueue(new Work(0));
        }

        try (var _ = server(storage, withBaggage).start()) {
            await(() -> jobSpans().size() == 1);
        }

        assertThat(tenantInHandler).containsExactly("acme");
    }

    @Test
    void anEarlierFilterThatFailsTheAttemptLeavesNoSpan() {
        JobFilter refuses = new JobFilter() {
            @Override
            public void beforeRun(Job job) {
                throw new IllegalStateException("refused");
            }
        };
        JobId id = new JobClient(storage).enqueue(new Work(0), JobOptions.defaults().withMaxRetries(0));

        try (var _ = server(storage, refuses, tracing).start()) {
            await(() -> !storage.find(id).orElseThrow().readyAt().isPresent());
        }

        assertThat(jobSpans()).isEmpty();
    }

    public static void greet(long userId) {
    }

    private BackgroundJobServer server(JobStorage jobs, JobFilter... filters) {
        var handlers = JobHandlerRegistry.builder().register(Work.class, (request, context) -> {
            currentInHandler.add(Span.current().getSpanContext().getSpanId());
            tenantInHandler.add(String.valueOf(Baggage.current().getEntryValue("tenant")));
            if (context.attempt() <= request.failures()) {
                throw new IllegalStateException("asked to fail");
            }
        }).build();
        BackgroundJobServer.Builder builder = BackgroundJobServer.builder(jobs, handlers)
                .queues("default", "emails")
                .retryFilter(RetryFilter.exponential(Duration.ofMillis(10), Duration.ofMillis(10)))
                .pollInterval(Duration.ofMillis(20));
        List.of(filters).forEach(builder::filter);
        return builder.build();
    }

    private static List<SpanData> jobSpans() {
        return OTEL.getSpans().stream().filter(span -> span.getKind() == SpanKind.CONSUMER).toList();
    }

    private static SpanData attempt(long number) {
        return jobSpans().stream()
                .filter(span -> span.getAttributes().get(AttributeKey.longKey("milau.job.attempt")) == number)
                .findFirst().orElseThrow();
    }

    private static String text(SpanData span, String key) {
        return span.getAttributes().get(AttributeKey.stringKey(key));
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
