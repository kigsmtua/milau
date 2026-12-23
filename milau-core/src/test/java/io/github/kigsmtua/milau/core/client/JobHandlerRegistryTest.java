package io.github.kigsmtua.milau.core.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobDescriptor;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.Lease;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class JobHandlerRegistryTest {

    @JobType("report.build")
    record BuildReport(String name) implements JobRequest {}

    @JobType("report.build")
    record AlsoBuildReport(String name) implements JobRequest {}

    @JobType("report.send")
    record SendReport(String to) implements JobRequest {}

    @JobType("not valid")
    record BadType() implements JobRequest {}

    private static final Instant T0 = Instant.parse("2026-12-21T10:00:00Z");

    private static Job processing(String type, String args) {
        var descriptor = new JobDescriptor(JobId.newId(), type, "default", "n", args, List.of("l"),
                Map.of("k", "v"), 2, T0);
        return Job.enqueued(descriptor).startProcessing(T0, new Lease("worker-1", T0.plusSeconds(30)));
    }

    @Test
    void findsTheRegistrationForEachType() {
        JobHandler<BuildReport> build = (request, context) -> { };
        JobHandler<SendReport> send = (request, context) -> { };

        JobHandlerRegistry registry = JobHandlerRegistry.builder()
                .register(BuildReport.class, build)
                .register(SendReport.class, send)
                .build();

        assertThat(registry.types()).containsExactlyInAnyOrder("report.build", "report.send");
        assertThat(registry.find("report.build").orElseThrow().requestType()).isEqualTo(BuildReport.class);
        assertThat(registry.find("report.send").orElseThrow().handler()).isSameAs(send);
        assertThat(registry.find("report.unknown")).isEmpty();
    }

    @Test
    void runReadsTheArgsAndPassesTheContext() throws Exception {
        var seen = new AtomicReference<String>();
        var contextSeen = new AtomicReference<JobContext>();
        JobHandlerRegistry registry = JobHandlerRegistry.builder()
                .register(BuildReport.class, (request, context) -> {
                    seen.set(request.name());
                    contextSeen.set(context);
                })
                .build();
        Job job = processing("report.build", "{\"name\":\"q4\"}");

        registry.find("report.build").orElseThrow().run(job, new JacksonJsonMapper());

        assertThat(seen).hasValue("q4");
        assertThat(contextSeen.get()).isEqualTo(new JobContext(job.id(), "report.build", "n", 1, 2, List.of("l"),
                Map.of("k", "v"), JobOutput.none()));
    }

    @Test
    void runPassesOnWhatTheHandlerThrows() {
        JobHandlerRegistry registry = JobHandlerRegistry.builder()
                .register(BuildReport.class, (request, context) -> {
                    throw new java.io.IOException("disk full");
                })
                .build();

        assertThatThrownBy(() -> registry.find("report.build").orElseThrow()
                .run(processing("report.build", "{\"name\":\"q4\"}"), new JacksonJsonMapper()))
                .isInstanceOf(java.io.IOException.class)
                .hasMessage("disk full");
    }

    @Test
    void runRefusesAJobOfAnotherType() {
        JobHandlerRegistry registry = JobHandlerRegistry.builder()
                .register(BuildReport.class, (request, context) -> { })
                .build();

        assertThatThrownBy(() -> registry.find("report.build").orElseThrow()
                .run(processing("report.send", "{\"to\":\"x\"}"), new JacksonJsonMapper()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void refusesDuplicateAndInvalidTypes() {
        JobHandlerRegistry.Builder builder = JobHandlerRegistry.builder()
                .register(BuildReport.class, (request, context) -> { });

        assertThatThrownBy(() -> builder.register(AlsoBuildReport.class, (request, context) -> { }))
                .hasMessageContaining("already registered");
        assertThatThrownBy(() -> builder.register(BadType.class, (request, context) -> { }))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
