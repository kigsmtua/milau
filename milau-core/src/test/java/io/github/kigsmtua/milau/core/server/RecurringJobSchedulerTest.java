package io.github.kigsmtua.milau.core.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.job.StateChange;
import io.github.kigsmtua.milau.core.recurring.MissedRunPolicy;
import io.github.kigsmtua.milau.core.recurring.RecurringJob;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import io.github.kigsmtua.milau.core.storage.JobStorageException;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.core.storage.RecurringJobStorage;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import io.github.kigsmtua.milau.testing.MutableClock;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RecurringJobSchedulerTest {

    private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");
    private static final Duration THRESHOLD = Duration.ofMinutes(1);

    private final MutableClock clock = new MutableClock(START);
    private final InMemoryJobStorage storage = new InMemoryJobStorage(clock);
    private final RecurringJobScheduler scheduler = new RecurringJobScheduler(storage, clock, THRESHOLD);

    @Test
    void aDueSlotGetsOneRunDueAtTheSlot() {
        save("hourly", Schedule.cron("0 * * * *"), MissedRunPolicy.RUN_ONCE);
        assertThat(scheduler.scheduleDue()).as("nothing is due yet").isZero();

        clock.set(Instant.parse("2026-01-01T01:00:00.400Z"));

        assertThat(scheduler.scheduleDue()).isEqualTo(1);
        assertThat(scheduler.scheduleDue()).as("the slot has its run").isZero();
        assertThat(slotsOfRuns()).containsExactly("2026-01-01T01:00:00Z");
        Job run = runs().getFirst();
        assertThat(((StateChange.Scheduled) run.current()).scheduledAt()).isEqualTo(Instant.parse("2026-01-01T01:00:00Z"));
        assertThat(run.isClaimableAt(clock.instant())).isTrue();
        assertThat(nextRunAt("hourly")).isEqualTo(Instant.parse("2026-01-01T02:00:00Z"));
    }

    @Test
    void lateSlotsWithinTheThresholdEachGetTheirRun() {
        save("ten-seconds", Schedule.every(Duration.ofSeconds(10)), MissedRunPolicy.SKIP);
        clock.advance(Duration.ofSeconds(45));

        assertThat(scheduler.scheduleDue()).isEqualTo(4);

        assertThat(slotsOfRuns()).containsExactly("2026-01-01T00:00:10Z", "2026-01-01T00:00:20Z",
                "2026-01-01T00:00:30Z", "2026-01-01T00:00:40Z");
        assertThat(nextRunAt("ten-seconds")).isEqualTo(START.plusSeconds(50));
    }

    @Test
    void runOnceReplacesEveryMissedRunWithOneRunNow() {
        save("hourly", Schedule.cron("0 * * * *"), MissedRunPolicy.RUN_ONCE);
        clock.set(Instant.parse("2026-01-01T05:00:30Z"));

        assertThat(scheduler.scheduleDue()).isEqualTo(1);

        assertThat(slotsOfRuns()).as("one run, for the first missed slot").containsExactly("2026-01-01T01:00:00Z");
        assertThat(runs().getFirst().isClaimableAt(clock.instant())).isTrue();
        assertThat(nextRunAt("hourly")).isEqualTo(Instant.parse("2026-01-01T06:00:00Z"));
    }

    @Test
    void skipDropsMissedRunsButKeepsALateOne() {
        save("skipping", Schedule.cron("0 * * * *"), MissedRunPolicy.SKIP);
        save("skipping-late", Schedule.cron("0 * * * *"), MissedRunPolicy.SKIP);
        clock.set(Instant.parse("2026-01-01T04:30:00Z"));
        RecurringJob skipping = storage.findRecurringJob("skipping").orElseThrow();
        assertThat(scheduler.plan(skipping, clock.instant()).runs()).isEmpty();

        clock.set(Instant.parse("2026-01-01T05:00:30Z"));
        assertThat(scheduler.scheduleDue()).isEqualTo(2);

        assertThat(slotsOfRuns()).as("only the slot within the threshold runs")
                .containsExactly("2026-01-01T05:00:00Z", "2026-01-01T05:00:00Z");
        assertThat(nextRunAt("skipping")).isEqualTo(Instant.parse("2026-01-01T06:00:00Z"));
    }

    @Test
    void skipWithNothingLateWaitsForTheNextSlot() {
        save("skipping", Schedule.cron("0 * * * *"), MissedRunPolicy.SKIP);
        clock.set(Instant.parse("2026-01-01T04:30:00Z"));

        assertThat(scheduler.scheduleDue()).isZero();

        assertThat(runs()).isEmpty();
        assertThat(nextRunAt("skipping")).isEqualTo(Instant.parse("2026-01-01T05:00:00Z"));
    }

    @Test
    void aLongBacklogWithinTheThresholdIsWorkedOffInBatches() {
        var lenient = new RecurringJobScheduler(storage, clock, Duration.ofMinutes(10));
        save("every-second", Schedule.every(Duration.ofSeconds(1)), MissedRunPolicy.RUN_ONCE);
        clock.advance(Duration.ofSeconds(250));

        assertThat(lenient.scheduleDue()).as("at most 100 runs per round").isEqualTo(100);
        assertThat(lenient.scheduleDue()).isEqualTo(100);
        assertThat(lenient.scheduleDue()).isEqualTo(50);

        assertThat(storage.findByState(JobState.SCHEDULED, PageRequest.first(1)).total()).isEqualTo(250);
        assertThat(nextRunAt("every-second")).isEqualTo(START.plusSeconds(251));
    }

    @Test
    void aRecurringJobDeletedOrChangedSinceItWasReadIsLeftForTheNextRound() {
        save("hourly", Schedule.cron("0 * * * *"), MissedRunPolicy.RUN_ONCE);
        clock.set(Instant.parse("2026-01-01T01:00:01Z"));
        RecurringJob read = storage.findRecurringJob("hourly").orElseThrow();
        save("hourly", Schedule.cron("30 * * * *"), MissedRunPolicy.RUN_ONCE);
        save("gone", Schedule.cron("0 * * * *"), MissedRunPolicy.RUN_ONCE);
        RecurringJob deleted = storage.findRecurringJob("gone").orElseThrow().withNextRunAt(read.nextRunAt());
        storage.deleteRecurringJob("gone");

        assertThat(scheduler.schedule(read, clock.instant())).isZero();
        assertThat(scheduler.schedule(deleted, clock.instant())).isZero();
        assertThat(runs()).isEmpty();
    }

    @Test
    void aRecurringJobThatFailsToScheduleDoesNotHoldUpTheOthers() {
        save("a-first", Schedule.cron("0 * * * *"), MissedRunPolicy.RUN_ONCE);
        save("b-broken", Schedule.cron("0 * * * *"), MissedRunPolicy.RUN_ONCE);
        save("c-last", Schedule.cron("0 * * * *"), MissedRunPolicy.RUN_ONCE);
        RecurringJobStorage failing = (RecurringJobStorage) Proxy.newProxyInstance(
                RecurringJobStorage.class.getClassLoader(), new Class<?>[] {RecurringJobStorage.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("scheduleRecurringRuns")
                            && ((RecurringJob) args[0]).id().equals("b-broken")) {
                        throw new JobStorageException("cannot schedule b-broken");
                    }
                    try {
                        return method.invoke(storage, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        clock.set(Instant.parse("2026-01-01T01:00:00.400Z"));

        assertThat(new RecurringJobScheduler(failing, clock, THRESHOLD).scheduleDue()).isEqualTo(2);

        assertThat(slotsOfRuns("a-first")).containsExactly("2026-01-01T01:00:00Z");
        assertThat(slotsOfRuns("c-last")).containsExactly("2026-01-01T01:00:00Z");
        assertThat(slotsOfRuns("b-broken")).isEmpty();
        assertThat(nextRunAt("b-broken")).as("left for the next round").isEqualTo(Instant.parse("2026-01-01T01:00:00Z"));
        assertThat(scheduler.scheduleDue()).as("the next round schedules it").isEqualTo(1);
        assertThat(slotsOfRuns("b-broken")).containsExactly("2026-01-01T01:00:00Z");
    }

    // ---------------------------------------------------------------- daylight saving time

    @Test
    void aRunAtATimeTheClocksFallBackThroughRunsOnce() {
        ZoneId newYork = ZoneId.of("America/New_York");
        Instant from = Instant.parse("2026-11-01T02:00:00Z");
        clock.set(from.minusSeconds(1));
        save("one-thirty", Schedule.cron("30 1 * * *", newYork), MissedRunPolicy.RUN_ONCE);
        save("hourly", Schedule.cron("0 * * * *", newYork), MissedRunPolicy.RUN_ONCE);

        // From 22:00 EDT on Oct 31 to 04:00 EST on Nov 1, one minute at a time.
        runMinuteByMinute(from, Instant.parse("2026-11-01T09:00:00Z"));

        assertThat(slotsOfRuns("one-thirty")).containsExactly("2026-11-01T05:30:00Z");
        assertThat(slotsOfRuns("hourly")).containsExactly("2026-11-01T02:00:00Z", "2026-11-01T03:00:00Z", "2026-11-01T04:00:00Z",
                "2026-11-01T05:00:00Z", "2026-11-01T06:00:00Z", "2026-11-01T07:00:00Z", "2026-11-01T08:00:00Z",
                "2026-11-01T09:00:00Z");
    }

    @Test
    void aRunAtATimeTheClocksSpringForwardOverIsSkippedThatDay() {
        ZoneId newYork = ZoneId.of("America/New_York");
        Instant from = Instant.parse("2026-03-08T05:00:00Z");
        clock.set(from.minusSeconds(1));
        save("two-thirty", Schedule.cron("30 2 * * *", newYork), MissedRunPolicy.RUN_ONCE);
        save("hourly", Schedule.cron("0 * * * *", newYork), MissedRunPolicy.RUN_ONCE);

        // From 00:00 EST on Mar 8 to 03:30 EDT on Mar 9, one minute at a time.
        runMinuteByMinute(from, Instant.parse("2026-03-09T07:30:00Z"));

        assertThat(slotsOfRuns("two-thirty")).as("Mar 8 has no 02:30; Mar 9 has")
                .containsExactly("2026-03-09T06:30:00Z");
        List<Instant> hourly = slotsOfRuns("hourly").stream().map(Instant::parse).toList();
        assertThat(hourly).as("every real hour, 01:00 EST then 03:00 EDT").hasSize(27)
                .contains(Instant.parse("2026-03-08T06:00:00Z"), Instant.parse("2026-03-08T07:00:00Z"));
        for (int i = 1; i < hourly.size(); i++) {
            assertThat(Duration.between(hourly.get(i - 1), hourly.get(i))).isEqualTo(Duration.ofHours(1));
        }
    }

    /** Runs a scheduling round every minute, a quarter second after the minute. */
    private void runMinuteByMinute(Instant from, Instant to) {
        for (Instant now = from; !now.isAfter(to); now = now.plus(Duration.ofMinutes(1))) {
            clock.set(now.plusMillis(250));
            scheduler.scheduleDue();
        }
    }

    // ---------------------------------------------------------------- helpers

    private void save(String id, Schedule schedule, MissedRunPolicy policy) {
        storage.saveRecurringJob(new RecurringJobDefinition(id, schedule, "test.recurring", "default", id, "{}",
                List.of(), Map.of(), 0, policy));
    }

    private Instant nextRunAt(String id) {
        return storage.findRecurringJob(id).orElseThrow().nextRunAt();
    }

    private List<Job> runs() {
        return storage.findByState(JobState.SCHEDULED, PageRequest.first(1000)).items();
    }

    private List<String> slotsOfRuns() {
        return runs().stream().map(run -> run.metadata().get(RecurringJobDefinition.SLOT_METADATA)).sorted().toList();
    }

    private List<String> slotsOfRuns(String id) {
        return runs().stream()
                .filter(run -> id.equals(run.metadata().get(RecurringJobDefinition.RECURRING_JOB_ID_METADATA)))
                .map(run -> run.metadata().get(RecurringJobDefinition.SLOT_METADATA))
                .sorted()
                .toList();
    }
}
