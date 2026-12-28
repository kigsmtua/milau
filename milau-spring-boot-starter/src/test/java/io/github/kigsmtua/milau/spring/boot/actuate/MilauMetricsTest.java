package io.github.kigsmtua.milau.spring.boot.actuate;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kigsmtua.milau.core.client.JobClient;
import io.github.kigsmtua.milau.core.client.JobHandler;
import io.github.kigsmtua.milau.core.client.JobHandlerRegistry;
import io.github.kigsmtua.milau.core.client.JobRequest;
import io.github.kigsmtua.milau.core.client.JobType;
import io.github.kigsmtua.milau.core.client.RecurringJobClient;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import io.github.kigsmtua.milau.core.server.BackgroundJobServer;
import io.github.kigsmtua.milau.core.server.JobFilter;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import io.github.kigsmtua.milau.micrometer.MilauMetrics;
import io.github.kigsmtua.milau.spring.boot.MilauAutoConfiguration;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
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
        runner.withUserConfiguration(OtherFilterConfig.class)
                .run(context -> assertThat(context.getBeanProvider(JobFilter.class).orderedStream().toList())
                        .hasSize(2)
                        .first().isInstanceOf(MilauMetrics.class));
    }

    @Test
    void measuresTheClientsAndTheServersStorageButLeavesTheStorageBeanAlone() {
        runner.run(context -> {
            var registry = new SimpleMeterRegistry();
            context.getBean(MilauMetrics.class).bindTo(registry);
            assertThat(context).hasSingleBean(InMemoryJobStorage.class);

            context.getBean(JobClient.class).enqueue(new Work(false));
            context.getBean(RecurringJobClient.class)
                    .createOrUpdate("later", Schedule.cron("0 0 1 1 *"), new Work(false));

            await(() -> counterCount(registry, "milau.jobs.succeeded") == 1);
            assertThat(counterCount(registry, "milau.jobs.enqueued")).isEqualTo(1);
            assertThat(registry.get("milau.storage.operations").tag("operation", "saveRecurringJob").timer().count())
                    .isEqualTo(1);
            assertThat(registry.get("milau.server.workers").gauge().value()).isPositive();
        });
    }

    @Test
    void monitorsEveryServerOfTheApplication() {
        runner.withUserConfiguration(TwoServersConfig.class).run(context -> {
            assertThat(context).hasNotFailed();
            var registry = new SimpleMeterRegistry();
            context.getBean(MilauMetrics.class).bindTo(registry);

            assertThat(registry.get("milau.server.workers").gauge().value()).isEqualTo(5);
        });
    }

    @Test
    void backsOffWithoutMicrometer() {
        runner.withClassLoader(new FilteredClassLoader("io.micrometer")).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean("milauMetrics");
            assertThat(context).hasSingleBean(JobClient.class);
        });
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

    private static double counterCount(SimpleMeterRegistry registry, String name) {
        Counter counter = registry.find(name).counter();
        return counter == null ? 0 : counter.count();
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
    static class OtherFilterConfig {
        @Bean
        JobFilter otherFilter() {
            return new JobFilter() {};
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class TwoServersConfig {
        @Bean
        BackgroundJobServer mailServer(JobStorage storage, JobHandlerRegistry handlers) {
            return BackgroundJobServer.builder(storage, handlers).queues("mail").workerCount(2).build();
        }

        @Bean
        BackgroundJobServer reportServer(JobStorage storage, JobHandlerRegistry handlers) {
            return BackgroundJobServer.builder(storage, handlers).queues("reports").workerCount(3).build();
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
