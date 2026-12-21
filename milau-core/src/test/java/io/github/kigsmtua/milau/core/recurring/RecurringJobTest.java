package io.github.kigsmtua.milau.core.recurring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobConstraints;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.job.StateChange;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RecurringJobTest {

    private static final Instant NOW = Instant.parse("2026-01-01T10:20:30.123456789Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private static RecurringJobDefinition definition(Schedule schedule, String name) {
        return new RecurringJobDefinition("reports.daily", schedule, "reports.build", "reports", name,
                "{\"kind\":\"daily\"}", List.of("reports"), Map.of("team", "finance"), 2, MissedRunPolicy.RUN_ONCE);
    }

    @Test
    void aNewRecurringJobIsDueAtItsFirstSlotAfterNow() {
        RecurringJob job = RecurringJob.create(definition(Schedule.cron("0 * * * *"), "daily"), NOW);

        assertThat(job.nextRunAt()).isEqualTo(Instant.parse("2026-01-01T11:00:00Z"));
        assertThat(job.createdAt()).isEqualTo(Instant.parse("2026-01-01T10:20:30.123456Z"));
        assertThat(job.updatedAt()).isEqualTo(job.createdAt());
        assertThat(job.version()).isZero();
        assertThat(job.id()).isEqualTo("reports.daily");
    }

    @Test
    void anEqualDefinitionChangesNothing() {
        RecurringJob job = RecurringJob.create(definition(Schedule.cron("0 * * * *"), "daily"), NOW).withVersion(4);

        assertThat(job.update(definition(Schedule.cron("0  *  * * *"), "daily"), NOW.plusSeconds(60))).isSameAs(job);
    }

    @Test
    void aChangeKeepsTheNextRunUnlessTheScheduleChanged() {
        RecurringJob job = RecurringJob.create(definition(Schedule.cron("0 * * * *"), "daily"), NOW).withVersion(4);
        Instant later = NOW.plus(Duration.ofMinutes(50));

        RecurringJob renamed = job.update(definition(Schedule.cron("0 * * * *"), "renamed"), later);
        RecurringJob rescheduled = job.update(definition(Schedule.cron("30 * * * *"), "daily"), later);

        assertThat(renamed.nextRunAt()).isEqualTo(job.nextRunAt());
        assertThat(renamed.updatedAt()).isEqualTo(later.truncatedTo(ChronoUnit.MICROS));
        assertThat(renamed.createdAt()).isEqualTo(job.createdAt());
        assertThat(renamed.version()).isEqualTo(4);
        assertThat(rescheduled.nextRunAt()).isEqualTo(Instant.parse("2026-01-01T11:30:00Z"));
        assertThatThrownBy(() -> job.update(new RecurringJobDefinition("other", Schedule.cron("@daily"), "t", "q", "n",
                "{}", List.of(), Map.of(), 0, MissedRunPolicy.SKIP), later))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aRunCarriesTheTemplateAndItsRecurringJobAndSlot() {
        RecurringJobDefinition definition = definition(Schedule.cron("0 * * * *"), "daily");
        Instant slot = Instant.parse("2026-01-01T10:00:00Z");

        Job run = definition.newRun(slot, CLOCK);
        Job triggered = definition.newTriggeredRun(CLOCK);

        assertThat(run.state()).isEqualTo(JobState.SCHEDULED);
        assertThat(((StateChange.Scheduled) run.current()).scheduledAt()).isEqualTo(slot);
        assertThat(run.isClaimableAt(NOW)).isTrue();
        assertThat(run.type()).isEqualTo("reports.build");
        assertThat(run.queue()).isEqualTo("reports");
        assertThat(run.name()).isEqualTo("daily");
        assertThat(run.args()).isEqualTo("{\"kind\":\"daily\"}");
        assertThat(run.labels()).containsExactly("reports");
        assertThat(run.maxRetries()).isEqualTo(2);
        assertThat(run.metadata()).containsExactlyInAnyOrderEntriesOf(Map.of(
                "team", "finance",
                RecurringJobDefinition.RECURRING_JOB_ID_METADATA, "reports.daily",
                RecurringJobDefinition.SLOT_METADATA, "2026-01-01T10:00:00Z"));
        assertThat(triggered.state()).isEqualTo(JobState.ENQUEUED);
        assertThat(triggered.metadata())
                .containsEntry(RecurringJobDefinition.RECURRING_JOB_ID_METADATA, "reports.daily")
                .doesNotContainKey(RecurringJobDefinition.SLOT_METADATA);
    }

    @Test
    void aDefinitionIsValidatedLikeAJob() {
        Schedule daily = Schedule.cron("@daily");
        assertThatThrownBy(() -> new RecurringJobDefinition("bad id", daily, "t", "q", "n", "{}", List.of(), Map.of(), 0,
                MissedRunPolicy.RUN_ONCE)).hasMessageContaining("recurring job id");
        assertThatThrownBy(() -> new RecurringJobDefinition("id", daily, "t", "q", "n", "[]", List.of(), Map.of(), 0,
                MissedRunPolicy.RUN_ONCE)).hasMessageContaining("args");
        assertThatThrownBy(() -> new RecurringJobDefinition("id", daily, "t", "q", "n", "{}", List.of(),
                Map.of(RecurringJobDefinition.SLOT_METADATA, "x"), 0, MissedRunPolicy.RUN_ONCE))
                .hasMessageContaining("reserved");
        var full = new HashMap<String, String>();
        for (int i = 0; i < JobConstraints.MAX_METADATA_ENTRIES - 1; i++) {
            full.put("key-" + i, "value");
        }
        assertThatThrownBy(() -> new RecurringJobDefinition("id", daily, "t", "q", "n", "{}", List.of(), full, 0,
                MissedRunPolicy.RUN_ONCE)).hasMessageContaining("metadata entries");
        assertThatThrownBy(() -> new RecurringJobDefinition("id", daily, "t", "q", "n", "{}", List.of(), Map.of(), 0,
                null)).isInstanceOf(NullPointerException.class);
    }
}
