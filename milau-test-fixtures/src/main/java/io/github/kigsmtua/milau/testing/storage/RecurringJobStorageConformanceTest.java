package io.github.kigsmtua.milau.testing.storage;

import static io.github.kigsmtua.milau.core.job.JobState.SCHEDULED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.recurring.MissedRunPolicy;
import io.github.kigsmtua.milau.core.recurring.RecurringJob;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import io.github.kigsmtua.milau.core.storage.ClaimRequest;
import io.github.kigsmtua.milau.core.storage.Page;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.core.storage.RecurringJobNotFoundException;
import io.github.kigsmtua.milau.core.storage.RecurringJobStorage;
import io.github.kigsmtua.milau.core.storage.RecurringJobVersionConflictException;
import io.github.kigsmtua.milau.core.storage.RecurringRun;
import io.github.kigsmtua.milau.core.storage.ScheduledRuns;
import io.github.kigsmtua.milau.testing.TestJobs;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.junit.jupiter.api.Test;

/**
 * The executable contract of {@link RecurringJobStorage}, on top of the whole
 * {@link JobStorageConformanceTest}, which this suite runs too. A provider that keeps recurring jobs extends this class instead
 * of {@link JobStorageConformanceTest}, and its {@link #createStorage(Clock)} returns a
 * {@link RecurringJobStorage}.
 */
public abstract class RecurringJobStorageConformanceTest extends JobStorageConformanceTest {

    /** Subclasses implement {@link #createStorage(Clock)}. */
    protected RecurringJobStorageConformanceTest() {
    }

    /**
     * Creates a new, empty storage for one test.
     *
     * @param clock the clock the storage must take all its time from
     * @return the storage under test
     */
    @Override
    protected abstract RecurringJobStorage createStorage(Clock clock);

    /**
     * Returns the storage under test.
     *
     * @return {@link #storage}, as the recurring job storage it is
     */
    protected RecurringJobStorage recurring() {
        return (RecurringJobStorage) storage;
    }

    // ---------------------------------------------------------------- save and find

    /** A new recurring job is stored at version 1 and is due at its first slot after now. */
    @Test
    public void saveCreatesARecurringJobDueAtItsFirstSlot() {
        clock.advance(Duration.ofMinutes(10));
        RecurringJobDefinition hourly = definition("hourly", Schedule.cron("0 * * * *"));

        RecurringJob stored = recurring().saveRecurringJob(hourly);

        assertThat(stored.definition()).isEqualTo(hourly);
        assertThat(stored.version()).isEqualTo(1);
        assertThat(stored.nextRunAt()).isEqualTo(START.plus(Duration.ofHours(1)));
        assertThat(stored.createdAt()).isEqualTo(clock.instant());
        assertThat(stored.updatedAt()).isEqualTo(clock.instant());
        assertThat(recurring().findRecurringJob("hourly")).contains(stored);
    }

    /** Every field of a definition, cron or interval, reads back as it was saved. */
    @Test
    public void saveKeepsEveryDefinitionField() {
        var cron = new RecurringJobDefinition("reports.paris", Schedule.cron("30 9 * * MON-FRI", ZoneId.of("Europe/Paris")),
                TestJobs.TYPE, QUEUE, "Paris report", "{\"region\":\"fr\",\"pages\":[1,2]}", List.of("reports", "eu"),
                Map.of("owner", "finance", "trace", "x\u0000y"), 7, MissedRunPolicy.SKIP);
        var interval = new RecurringJobDefinition("sync", Schedule.every(Duration.ofMinutes(15)), TestJobs.TYPE,
                "other", "sync", "{}", List.of(), Map.of(), 0, MissedRunPolicy.RUN_ONCE);

        RecurringJob storedCron = recurring().saveRecurringJob(cron);
        RecurringJob storedInterval = recurring().saveRecurringJob(interval);

        assertThat(recurring().findRecurringJob("reports.paris")).contains(storedCron);
        assertThat(recurring().findRecurringJob("sync")).contains(storedInterval);
        assertThat(storedCron.definition()).isEqualTo(cron);
        assertThat(storedInterval.definition()).isEqualTo(interval);
        assertThat(storedInterval.nextRunAt()).isEqualTo(START.plus(Duration.ofMinutes(15)));
    }

    /** Saving an equal definition again changes nothing, not even the version or the update time. */
    @Test
    public void savingAnEqualDefinitionAgainChangesNothing() {
        RecurringJob first = recurring().saveRecurringJob(definition("daily", Schedule.cron("@daily")));
        clock.advance(Duration.ofMinutes(5));

        RecurringJob again = recurring().saveRecurringJob(definition("daily", Schedule.cron("@daily")));

        assertThat(again).isEqualTo(first);
        assertThat(recurring().findRecurringJob("daily")).contains(first);
    }

    /**
     * A changed definition moves to the next version. Its next run stays unless the schedule changed,
     * in which case it moves to the new schedule's first slot after now.
     */
    @Test
    public void savingAChangedDefinitionUpdatesItAndMovesTheNextRunOnlyForANewSchedule() {
        RecurringJob first = recurring().saveRecurringJob(definition("job", Schedule.cron("0 12 * * *")));
        clock.advance(Duration.ofHours(1));

        RecurringJob renamed = recurring().saveRecurringJob(new RecurringJobDefinition("job", Schedule.cron("0 12 * * *"),
                TestJobs.TYPE, QUEUE, "renamed", "{}", List.of(), Map.of(), 3, MissedRunPolicy.RUN_ONCE));
        assertThat(renamed.version()).isEqualTo(2);
        assertThat(renamed.definition().name()).isEqualTo("renamed");
        assertThat(renamed.nextRunAt()).isEqualTo(first.nextRunAt());
        assertThat(renamed.createdAt()).isEqualTo(first.createdAt());
        assertThat(renamed.updatedAt()).isEqualTo(clock.instant());

        RecurringJob rescheduled = recurring().saveRecurringJob(definition("job", Schedule.cron("30 * * * *")));
        assertThat(rescheduled.version()).isEqualTo(3);
        assertThat(rescheduled.nextRunAt()).isEqualTo(START.plus(Duration.ofMinutes(90)));
        assertThat(recurring().findRecurringJob("job")).contains(rescheduled);
    }

    /** Servers registering the same recurring job at once store it once. */
    @Test
    public void concurrentSavesOfTheSameDefinitionStoreItOnce() {
        var saved = new ConcurrentLinkedQueue<RecurringJob>();

        runConcurrently(16, index -> saved.add(recurring().saveRecurringJob(definition("shared", Schedule.cron("@hourly")))));

        RecurringJob stored = recurring().findRecurringJob("shared").orElseThrow();
        assertThat(stored.version()).isEqualTo(1);
        assertThat(saved).allSatisfy(each -> assertThat(each).isEqualTo(stored));
    }

    /** An unknown id finds nothing. */
    @Test
    public void findRecurringJobReturnsEmptyForAnUnknownId() {
        assertThat(recurring().findRecurringJob("missing")).isEmpty();
    }

    /** Recurring jobs page by id. */
    @Test
    public void findRecurringJobsPagesById() {
        for (String id : List.of("c", "a", "e", "b", "d")) {
            recurring().saveRecurringJob(definition(id, Schedule.cron("@daily")));
        }

        Page<RecurringJob> first = recurring().findRecurringJobs(PageRequest.first(2));
        Page<RecurringJob> second = recurring().findRecurringJobs(first.request().next());
        Page<RecurringJob> third = recurring().findRecurringJobs(second.request().next());
        Page<RecurringJob> past = recurring().findRecurringJobs(new PageRequest(10, 2));

        assertThat(first.items()).extracting(RecurringJob::id).containsExactly("a", "b");
        assertThat(second.items()).extracting(RecurringJob::id).containsExactly("c", "d");
        assertThat(third.items()).extracting(RecurringJob::id).containsExactly("e");
        assertThat(first.total()).isEqualTo(5);
        assertThat(third.hasNext()).isFalse();
        assertThat(past.items()).isEmpty();
        assertThat(past.total()).isEqualTo(5);
    }

    /** Only recurring jobs due by the given time are found, earliest next run first, up to the limit. */
    @Test
    public void findDueRecurringJobsReturnsOnlyDueOnesEarliestFirst() {
        recurring().saveRecurringJob(definition("every-30m", Schedule.every(Duration.ofMinutes(30))));
        recurring().saveRecurringJob(definition("every-10m", Schedule.every(Duration.ofMinutes(10))));
        recurring().saveRecurringJob(definition("every-10m-too", Schedule.every(Duration.ofMinutes(10))));
        recurring().saveRecurringJob(definition("hourly", Schedule.every(Duration.ofHours(1))));

        Instant dueBy = START.plus(Duration.ofMinutes(30));

        assertThat(recurring().findDueRecurringJobs(dueBy, 100)).extracting(RecurringJob::id)
                .containsExactly("every-10m", "every-10m-too", "every-30m");
        assertThat(recurring().findDueRecurringJobs(dueBy, 2)).extracting(RecurringJob::id)
                .containsExactly("every-10m", "every-10m-too");
        assertThat(recurring().findDueRecurringJobs(START, 100)).isEmpty();
    }

    // ---------------------------------------------------------------- scheduling runs

    /** Scheduling stores the runs at version 1 and moves the next run on, at the next version. */
    @Test
    public void scheduleRecurringRunsCreatesTheRunsAndMovesTheNextRun() {
        RecurringJob job = recurring().saveRecurringJob(definition("often", Schedule.every(Duration.ofMinutes(1))));
        clock.advance(Duration.ofMinutes(2));
        Instant first = job.nextRunAt();
        Instant second = first.plus(Duration.ofMinutes(1));

        ScheduledRuns scheduled = recurring().scheduleRecurringRuns(job,
                List.of(run(job, first), run(job, second)), second.plus(Duration.ofMinutes(1)));

        assertThat(scheduled.recurringJob()).isEqualTo(job.withNextRunAt(second.plus(Duration.ofMinutes(1))).withVersion(2));
        assertThat(recurring().findRecurringJob("often")).contains(scheduled.recurringJob());
        assertThat(scheduled.created()).hasSize(2);
        for (Job created : scheduled.created()) {
            assertThat(created.version()).isEqualTo(1);
            assertThat(storage.find(created.id())).contains(created);
        }
        assertThat(scheduled.created()).extracting(run -> run.metadata().get(RecurringJobDefinition.SLOT_METADATA))
                .containsExactly(first.toString(), second.toString());
        assertThat(storage.claim(new ClaimRequest(QUEUE, "worker", 10, LEASE))).hasSize(2);
    }

    /** A scheduler that read an older version stores nothing. */
    @Test
    public void scheduleRecurringRunsRefusesAStaleVersionAndStoresNothing() {
        RecurringJob job = recurring().saveRecurringJob(definition("job", Schedule.every(Duration.ofMinutes(1))));
        clock.advance(Duration.ofMinutes(1));
        RecurringJob moved = recurring().scheduleRecurringRuns(job, List.of(), job.nextRunAt().plusSeconds(60))
                .recurringJob();
        RecurringRun lateRun = run(job, job.nextRunAt());

        assertThatThrownBy(() -> recurring().scheduleRecurringRuns(job, List.of(lateRun), job.nextRunAt()))
                .isInstanceOfSatisfying(RecurringJobVersionConflictException.class, e -> {
                    assertThat(e.recurringJobId()).isEqualTo("job");
                    assertThat(e.expectedVersion()).isEqualTo(1);
                    assertThat(e.actualVersion()).isEqualTo(2);
                });

        assertThat(storage.find(lateRun.job().id())).isEmpty();
        assertThat(recurring().findRecurringJob("job")).contains(moved);
    }

    /** Two runs for one slot in a single call are refused, and nothing is stored. */
    @Test
    public void scheduleRecurringRunsRefusesTwoRunsForOneSlot() {
        RecurringJob job = recurring().saveRecurringJob(definition("job", Schedule.every(Duration.ofMinutes(1))));
        RecurringRun one = run(job, job.nextRunAt());
        RecurringRun two = run(job, job.nextRunAt());

        assertThatThrownBy(() -> recurring().scheduleRecurringRuns(job, List.of(one, two), job.nextRunAt()))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(storage.find(one.job().id())).isEmpty();
        assertThat(recurring().findRecurringJob("job")).contains(job);
    }

    /**
     * A slot that already has a run never gets a second one, even when a scheduler at the current
     * version asks for it again: the uniqueness is on recurring job id and slot, not only on the
     * version.
     */
    @Test
    public void aSlotNeverGetsASecondRun() {
        RecurringJob job = recurring().saveRecurringJob(definition("job", Schedule.every(Duration.ofMinutes(1))));
        clock.advance(Duration.ofMinutes(5));
        Instant slot = job.nextRunAt();
        RecurringJob scheduled = recurring().scheduleRecurringRuns(job, List.of(run(job, slot)), slot.plusSeconds(60))
                .recurringJob();
        RecurringJob current = recurring().saveRecurringJob(new RecurringJobDefinition("job",
                Schedule.every(Duration.ofMinutes(1)), TestJobs.TYPE, QUEUE, "changed", "{}", List.of(), Map.of(), 3,
                MissedRunPolicy.RUN_ONCE));
        assertThat(current.version()).isEqualTo(scheduled.version() + 1);
        RecurringRun again = run(current, slot);
        RecurringRun next = run(current, slot.plusSeconds(60));

        ScheduledRuns second = recurring().scheduleRecurringRuns(current, List.of(again, next), slot.plusSeconds(120));

        assertThat(second.created()).extracting(Job::id).containsExactly(next.job().id());
        assertThat(storage.find(again.job().id())).isEmpty();
        assertThat(second.recurringJob().nextRunAt()).isEqualTo(slot.plusSeconds(120));
        assertThat(storage.findByState(SCHEDULED, PageRequest.first(10)).total()).isEqualTo(2);
    }

    /** Scheduling a deleted recurring job stores nothing. */
    @Test
    public void scheduleRecurringRunsRefusesADeletedRecurringJob() {
        RecurringJob job = recurring().saveRecurringJob(definition("gone", Schedule.every(Duration.ofMinutes(1))));
        recurring().deleteRecurringJob("gone");
        RecurringRun lateRun = run(job, job.nextRunAt());

        assertThatThrownBy(() -> recurring().scheduleRecurringRuns(job, List.of(lateRun), job.nextRunAt()))
                .isInstanceOf(RecurringJobNotFoundException.class);
        assertThat(storage.find(lateRun.job().id())).isEmpty();
    }

    /** Deleting a recurring job keeps the runs it already has. */
    @Test
    public void deleteRecurringJobKeepsItsRuns() {
        RecurringJob job = recurring().saveRecurringJob(definition("job", Schedule.every(Duration.ofMinutes(1))));
        clock.advance(Duration.ofMinutes(1));
        Job made = recurring().scheduleRecurringRuns(job, List.of(run(job, job.nextRunAt())), clock.instant().plusSeconds(60))
                .created().getFirst();

        assertThat(recurring().deleteRecurringJob("job")).isTrue();

        assertThat(recurring().findRecurringJob("job")).isEmpty();
        assertThat(storage.find(made.id())).contains(made);
        assertThat(recurring().deleteRecurringJob("job")).isFalse();
        assertThat(recurring().findDueRecurringJobs(clock.instant().plus(Duration.ofDays(1)), 10)).isEmpty();
    }

    /** A run's job is purged like any other job once it finished. */
    @Test
    public void runsArePurgedLikeOtherJobs() {
        RecurringJob job = recurring().saveRecurringJob(definition("job", Schedule.every(Duration.ofMinutes(1))));
        clock.advance(Duration.ofMinutes(1));
        recurring().scheduleRecurringRuns(job, List.of(run(job, job.nextRunAt())), clock.instant().plusSeconds(60));
        Job claimed = storage.claim(new ClaimRequest(QUEUE, "worker", 1, LEASE)).getFirst();
        storage.complete(claimed);
        clock.advance(Duration.ofHours(1));

        assertThat(storage.purge(JobState.SUCCEEDED, Duration.ofMinutes(30), 10)).isEqualTo(1);

        assertThat(storage.find(claimed.id())).isEmpty();
        assertThat(recurring().findRecurringJob("job")).isPresent();
    }

    // ---------------------------------------------------------------- concurrency

    /**
     * Schedulers racing for the same recurring job, as two servers that both believe they are the
     * master would, make exactly one run per slot.
     */
    @Test
    public void racingSchedulersMakeExactlyOneRunPerSlot() {
        recurring().saveRecurringJob(definition("racy", Schedule.every(Duration.ofSeconds(1))));
        clock.advance(Duration.ofSeconds(200));
        Instant now = clock.instant();
        var conflicts = new ConcurrentLinkedQueue<String>();

        runConcurrently(16, scheduler -> {
            while (true) {
                List<RecurringJob> due = recurring().findDueRecurringJobs(now, 10);
                if (due.isEmpty()) {
                    return;
                }
                RecurringJob read = due.getFirst();
                // Small, overlapping batches, so schedulers often ask for slots another one made.
                var runs = new ArrayList<RecurringRun>();
                Instant slot = read.nextRunAt();
                for (int i = 0; i < 1 + scheduler % 7 && !slot.isAfter(now); i++) {
                    runs.add(run(read, slot));
                    slot = slot.plusSeconds(1);
                }
                try {
                    recurring().scheduleRecurringRuns(read, runs, slot);
                } catch (RecurringJobVersionConflictException e) {
                    conflicts.add(e.getMessage());
                }
            }
        });

        List<String> slots = storage.findByState(SCHEDULED, PageRequest.first(PageRequest.MAX_LIMIT)).items().stream()
                .map(run -> run.metadata().get(RecurringJobDefinition.SLOT_METADATA))
                .sorted()
                .toList();
        assertThat(slots).hasSize(200).doesNotHaveDuplicates();
        assertThat(slots.getFirst()).isEqualTo(START.plusSeconds(1).toString());
        assertThat(slots.getLast()).isEqualTo(START.plusSeconds(200).toString());
        assertThat(recurring().findRecurringJob("racy").orElseThrow().nextRunAt()).isEqualTo(START.plusSeconds(201));
    }

    // ---------------------------------------------------------------- helpers

    /**
     * Makes a definition of the test job type on the conformance queue.
     *
     * @param id the recurring job id
     * @param schedule when it runs
     * @return the definition
     */
    protected static RecurringJobDefinition definition(String id, Schedule schedule) {
        return new RecurringJobDefinition(id, schedule, TestJobs.TYPE, QUEUE, "recurring " + id, "{}", List.of(),
                Map.of(), 3, MissedRunPolicy.RUN_ONCE);
    }

    private RecurringRun run(RecurringJob recurringJob, Instant slot) {
        return new RecurringRun(slot, recurringJob.definition().newRun(slot, clock));
    }
}
