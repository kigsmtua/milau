package io.github.kigsmtua.milau.spring.boot.actuate;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kigsmtua.milau.core.client.JobClient;
import io.github.kigsmtua.milau.core.client.JobHandler;
import io.github.kigsmtua.milau.core.client.JobRequest;
import io.github.kigsmtua.milau.core.client.JobType;
import io.github.kigsmtua.milau.core.server.BackgroundJobServer;
import io.github.kigsmtua.milau.spring.boot.MilauAutoConfiguration;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

class MilauMetricsTest {

    @JobType("test.metrics.work")
    record Work(boolean fail) implements JobRequest {}

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(MilauAutoConfiguration.class, MilauMetricsAutoConfiguration.class))
            .withUserConfiguration(WorkConfig.class)
            .withPropertyValues(
                    "milau.background-job-server.poll-interval=50ms",
                    "milau.background-job-server.heartbeat-interval=200ms",
                    "milau.metrics.refresh-interval=100ms");

    @Test
    void timesJobsAndCountsJobsAndServers() {
        runner.run(context -> {
            var registry = new SimpleMeterRegistry();
            context.getBean(MilauMetrics.class).bindTo(registry);
            JobClient client = context.getBean(JobClient.class);

            client.enqueue(new Work(false));
            client.enqueue(new Work(true));

            await(() -> timerCount(registry, "success") == 1 && timerCount(registry, "failure") == 1);
            await(() -> gauge(registry, "milau.jobs", "succeeded") == 1);
            // The failed attempt is retried later: the job waits, SCHEDULED.
            await(() -> gauge(registry, "milau.jobs", "scheduled") == 1);
            assertThat(gauge(registry, "milau.jobs", "failed")).isZero();
            await(() -> registry.get("milau.servers").gauge().value() == 1);
            await(() -> registry.get("milau.server.master").gauge().value() == 1);
            assertThat(registry.get("milau.server.jobs.running").gauge().value()).isZero();
            assertThat(registry.get("milau.jobs.processing").tag("outcome", "success").timer().getId().getTags())
                    .extracting(tag -> tag.getKey() + "=" + tag.getValue())
                    .contains("queue=default", "type=test.metrics.work");
        });
    }

    @Test
    void runFirstAmongTheJobFilters() {
        runner.run(context -> assertThat(context.getBean(MilauMetrics.class).getOrder())
                .isEqualTo(org.springframework.core.Ordered.HIGHEST_PRECEDENCE));
    }

    @Test
    void withoutAServerOnlyStorageIsMeasured() {
        runner.withPropertyValues("milau.background-job-server.enabled=false").run(context -> {
            var registry = new SimpleMeterRegistry();
            context.getBean(MilauMetrics.class).bindTo(registry);

            assertThat(context).doesNotHaveBean(BackgroundJobServer.class);
            assertThat(registry.find("milau.server.master").gauge()).isNull();
            context.getBean(JobClient.class).enqueue(new Work(false));
            await(() -> gauge(registry, "milau.jobs", "enqueued") == 1);
        });
    }

    @Test
    void canBeTurnedOff() {
        runner.withPropertyValues("milau.metrics.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(MilauMetrics.class));
    }

    private static double timerCount(SimpleMeterRegistry registry, String outcome) {
        Timer timer = registry.find("milau.jobs.processing").tag("outcome", outcome).timer();
        return timer == null ? 0 : timer.count();
    }

    private static double gauge(SimpleMeterRegistry registry, String name, String state) {
        Gauge gauge = registry.get(name).tag("state", state).gauge();
        return gauge.value();
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("condition not met within 20 seconds");
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class WorkConfig {
        @Bean
        JobHandler<Work> workHandler() {
            return (request, context) -> {
                if (request.fail()) {
                    throw new IllegalStateException("asked to fail");
                }
            };
        }
    }
}
