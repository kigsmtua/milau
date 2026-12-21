package io.github.kigsmtua.milau.core.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.recurring.MissedRunPolicy;
import io.github.kigsmtua.milau.core.recurring.RecurringJob;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.core.storage.RecurringJobNotFoundException;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import io.github.kigsmtua.milau.testing.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class RecurringJobClientTest {

    @JobType("reports.daily")
    record DailyReport(String region) implements JobRequest {}

    @JobType("reports.cleanup")
    record Cleanup() implements JobRequest {}

    private static final Instant NOW = Instant.parse("2026-12-21T10:15:30Z");

    private final MutableClock clock = new MutableClock(NOW);
    private final InMemoryJobStorage storage = new InMemoryJobStorage(clock);
    private final RecurringJobClient recurring = new RecurringJobClient(storage, new JacksonJsonMapper(), clock);

    @Test
    void createOrUpdateStoresTheRequestAndOptionsAsTheTemplate() {
        Schedule weekdays = Schedule.cron("0 9 * * MON-FRI", ZoneId.of("Africa/Nairobi"));

        RecurringJob stored = recurring.createOrUpdate("reports.daily.ke", weekdays, new DailyReport("ke"),
                JobOptions.defaults().withQueue("reports").withLabels("daily").withMaxRetries(1), MissedRunPolicy.SKIP);

        RecurringJobDefinition definition = stored.definition();
        assertThat(definition.schedule()).isEqualTo(weekdays);
        assertThat(definition.type()).isEqualTo("reports.daily");
        assertThat(definition.name()).isEqualTo("reports.daily");
        assertThat(definition.args()).isEqualTo("{\"region\":\"ke\"}");
        assertThat(definition.queue()).isEqualTo("reports");
        assertThat(definition.labels()).containsExactly("daily");
        assertThat(definition.maxRetries()).isEqualTo(1);
        assertThat(definition.missedRunPolicy()).isEqualTo(MissedRunPolicy.SKIP);
        assertThat(stored.nextRunAt()).isEqualTo(Instant.parse("2026-12-22T06:00:00Z"));
        assertThat(recurring.find("reports.daily.ke")).contains(stored);
    }

    @Test
    void createOrUpdateIsIdempotent() {
        RecurringJob first = recurring.createOrUpdate("cleanup", Schedule.every(Duration.ofHours(1)), new Cleanup());
        clock.advance(Duration.ofMinutes(10));

        RecurringJob again = recurring.createOrUpdate("cleanup", Schedule.every(Duration.ofHours(1)), new Cleanup());

        assertThat(again).isEqualTo(first);
        assertThat(again.definition().missedRunPolicy()).isEqualTo(MissedRunPolicy.RUN_ONCE);
    }

    @Test
    void triggerRunsTheRecurringJobOnceNowWithoutTouchingItsSchedule() {
        RecurringJob stored = recurring.createOrUpdate("cleanup", Schedule.cron("@daily"), new Cleanup());

        JobId run = recurring.trigger("cleanup");

        Job job = storage.find(run).orElseThrow();
        assertThat(job.state()).isEqualTo(JobState.ENQUEUED);
        assertThat(job.type()).isEqualTo("reports.cleanup");
        assertThat(job.metadata()).containsEntry(RecurringJobDefinition.RECURRING_JOB_ID_METADATA, "cleanup");
        assertThat(recurring.find("cleanup")).contains(stored);
        assertThatThrownBy(() -> recurring.trigger("missing"))
                .isInstanceOfSatisfying(RecurringJobNotFoundException.class,
                        e -> assertThat(e.recurringJobId()).isEqualTo("missing"));
    }

    @Test
    void deleteAndList() {
        recurring.createOrUpdate("b", Schedule.cron("@daily"), new Cleanup());
        recurring.createOrUpdate("a", Schedule.cron("@daily"), new Cleanup());

        assertThat(recurring.list(PageRequest.first(10)).items()).extracting(RecurringJob::id).containsExactly("a", "b");
        assertThat(recurring.delete("a")).isTrue();
        assertThat(recurring.delete("a")).isFalse();
        assertThat(recurring.list(PageRequest.first(10)).items()).extracting(RecurringJob::id).containsExactly("b");
    }

    @Nested
    class Annotation {

        @Recurring(id = "cleanup.nightly", cron = "0 3 * * *", zone = "Europe/Paris", queue = "maintenance",
                missedRunPolicy = MissedRunPolicy.SKIP)
        static final class NightlyCleanup implements JobHandler<Cleanup> {
            @Override
            public void handle(Cleanup request, JobContext context) {
            }
        }

        @Recurring(id = "cleanup.often", interval = "PT10M")
        static final class OftenCleanup implements JobHandler<DailyReport> {
            @Override
            public void handle(DailyReport request, JobContext context) {
            }
        }

        @Recurring(id = "both", cron = "@daily", interval = "PT1H")
        static final class Both implements JobHandler<Cleanup> {
            @Override
            public void handle(Cleanup request, JobContext context) {
            }
        }

        @Recurring(id = "neither")
        static final class Neither implements JobHandler<Cleanup> {
            @Override
            public void handle(Cleanup request, JobContext context) {
            }
        }

        @Recurring(id = "bad-zone", cron = "@daily", zone = "Mars/Olympus")
        static final class BadZone implements JobHandler<Cleanup> {
            @Override
            public void handle(Cleanup request, JobContext context) {
            }
        }

        @Recurring(id = "bad-cron", cron = "0 0 30 2 *")
        static final class BadCron implements JobHandler<Cleanup> {
            @Override
            public void handle(Cleanup request, JobContext context) {
            }
        }

        @Recurring(id = "cleanup.nightly", cron = "@daily")
        static final class SameId implements JobHandler<DailyReport> {
            @Override
            public void handle(DailyReport request, JobContext context) {
            }
        }

        @Test
        void theRegistryCollectsTheRecurringJobsItsHandlersDeclare() {
            JobHandlerRegistry registry = JobHandlerRegistry.builder()
                    .register(Cleanup.class, new NightlyCleanup())
                    .register(DailyReport.class, new OftenCleanup())
                    .build();

            assertThat(registry.recurringJobs()).extracting(RecurringJobDefinition::id)
                    .containsExactlyInAnyOrder("cleanup.nightly", "cleanup.often");
            RecurringJobDefinition nightly = registry.recurringJobs().stream()
                    .filter(definition -> definition.id().equals("cleanup.nightly")).findFirst().orElseThrow();
            assertThat(nightly.schedule()).isEqualTo(Schedule.cron("0 3 * * *", ZoneId.of("Europe/Paris")));
            assertThat(nightly.type()).isEqualTo("reports.cleanup");
            assertThat(nightly.queue()).isEqualTo("maintenance");
            assertThat(nightly.args()).isEqualTo("{}");
            assertThat(nightly.missedRunPolicy()).isEqualTo(MissedRunPolicy.SKIP);
            RecurringJobDefinition often = registry.recurringJobs().stream()
                    .filter(definition -> definition.id().equals("cleanup.often")).findFirst().orElseThrow();
            assertThat(often.schedule()).isEqualTo(Schedule.every(Duration.ofMinutes(10)));
            assertThat(often.queue()).isEqualTo("default");
            assertThat(often.missedRunPolicy()).isEqualTo(MissedRunPolicy.RUN_ONCE);
        }

        @Test
        void handlersWithoutTheAnnotationDeclareNothing() {
            JobHandlerRegistry registry = JobHandlerRegistry.builder()
                    .register(Cleanup.class, (request, context) -> { })
                    .build();

            assertThat(registry.recurringJobs()).isEmpty();
        }

        @Test
        void anInvalidAnnotationFailsTheRegistry() {
            for (JobHandler<Cleanup> handler : List.<JobHandler<Cleanup>>of(new Both(), new Neither(), new BadZone(),
                    new BadCron())) {
                assertThatThrownBy(() -> JobHandlerRegistry.builder().register(Cleanup.class, handler).build())
                        .as(handler.getClass().getSimpleName())
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining(handler.getClass().getName());
            }
            assertThatThrownBy(() -> JobHandlerRegistry.builder()
                    .register(Cleanup.class, new NightlyCleanup())
                    .register(DailyReport.class, new SameId())
                    .build())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("cleanup.nightly");
        }
    }
}
