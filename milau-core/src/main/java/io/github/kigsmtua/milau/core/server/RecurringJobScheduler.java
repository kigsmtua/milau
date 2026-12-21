package io.github.kigsmtua.milau.core.server;

import io.github.kigsmtua.milau.core.recurring.MissedRunPolicy;
import io.github.kigsmtua.milau.core.recurring.RecurringJob;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import io.github.kigsmtua.milau.core.storage.RecurringJobNotFoundException;
import io.github.kigsmtua.milau.core.storage.RecurringJobStorage;
import io.github.kigsmtua.milau.core.storage.RecurringJobVersionConflictException;
import io.github.kigsmtua.milau.core.storage.RecurringRun;
import io.github.kigsmtua.milau.core.storage.ScheduledRuns;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Makes the runs of due recurring jobs. The master server calls {@link #scheduleDue()} on a timer.
 *
 * <p>For each recurring job whose next run is due it works out the runs to make, then hands them and
 * the new next run to {@link RecurringJobStorage#scheduleRecurringRuns}, which stores both
 * atomically, at most one run per slot, and only if nobody scheduled the recurring job in the
 * meantime. Two schedulers racing (two servers that both believe they are the master, for a moment)
 * therefore still make each slot's run exactly once.
 *
 * <p>Which runs: every slot from the next run up to now gets a run, scheduled at its slot so it is
 * claimable at once. Slots that came due more than {@code missedRunThreshold} ago were missed, which
 * happens only when no server was scheduling; the recurring job's {@link MissedRunPolicy} decides
 * about them. {@link MissedRunPolicy#RUN_ONCE} makes one run, for the first missed slot, in place of
 * every slot up to now; {@link MissedRunPolicy#SKIP} drops them.
 */
final class RecurringJobScheduler {

    private static final Logger LOG = LoggerFactory.getLogger(RecurringJobScheduler.class);

    /** How many due recurring jobs one read returns, and how many reads one round makes at most. */
    static final int BATCH_SIZE = 100;
    static final int MAX_BATCHES = 10;

    /** The most runs one recurring job gets in one round; the rest come in the next round. */
    static final int MAX_RUNS_PER_ROUND = 100;

    private final RecurringJobStorage storage;
    private final Clock clock;
    private final Duration missedRunThreshold;

    RecurringJobScheduler(RecurringJobStorage storage, Clock clock, Duration missedRunThreshold) {
        this.storage = Objects.requireNonNull(storage, "storage");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.missedRunThreshold = Objects.requireNonNull(missedRunThreshold, "missedRunThreshold");
    }

    /**
     * Makes the runs of every due recurring job.
     *
     * @return how many runs were created
     */
    int scheduleDue() {
        int created = 0;
        for (int batch = 0; batch < MAX_BATCHES; batch++) {
            Instant now = clock.instant();
            List<RecurringJob> due = storage.findDueRecurringJobs(now, BATCH_SIZE);
            for (RecurringJob recurringJob : due) {
                created += schedule(recurringJob, now);
            }
            if (due.size() < BATCH_SIZE) {
                break;
            }
        }
        return created;
    }

    /**
     * Makes the runs of one due recurring job; returns how many were created. A recurring job that
     * fails to schedule is logged and left for the next round, so it cannot hold up the others.
     */
    int schedule(RecurringJob recurringJob, Instant now) {
        try {
            Plan plan = plan(recurringJob, now);
            ScheduledRuns stored = storage.scheduleRecurringRuns(recurringJob, plan.runs(), plan.nextRunAt());
            if (plan.missed()) {
                LOG.info("Recurring job {} missed its runs from {}; {}", recurringJob.id(),
                        recurringJob.nextRunAt(), recurringJob.definition().missedRunPolicy() == MissedRunPolicy.SKIP
                                ? "skipped them" : "made one run in their place");
            }
            LOG.debug("Recurring job {}: created {} runs, next run at {}", recurringJob.id(),
                    stored.created().size(), plan.nextRunAt());
            return stored.created().size();
        } catch (RecurringJobVersionConflictException | RecurringJobNotFoundException e) {
            // Updated, deleted or scheduled by another server since it was read; the next round
            // sees the current state.
            LOG.debug("Recurring job {} changed before it could be scheduled", recurringJob.id(), e);
            return 0;
        } catch (RuntimeException e) {
            LOG.warn("Could not schedule recurring job {}; trying again next round", recurringJob.id(), e);
            return 0;
        }
    }

    /**
     * The runs a due recurring job needs at {@code now}, and its next run afterwards.
     *
     * @param runs the runs to create
     * @param nextRunAt the next run after them
     * @param missed whether slots older than the threshold were found
     */
    record Plan(List<RecurringRun> runs, Instant nextRunAt, boolean missed) {
    }

    Plan plan(RecurringJob recurringJob, Instant now) {
        RecurringJobDefinition definition = recurringJob.definition();
        Schedule schedule = definition.schedule();
        Instant cursor = recurringJob.nextRunAt();
        var runs = new ArrayList<RecurringRun>();
        Instant cutoff = now.minus(missedRunThreshold);
        boolean missed = cursor.isBefore(cutoff);
        if (missed) {
            switch (definition.missedRunPolicy()) {
                case RUN_ONCE -> {
                    runs.add(new RecurringRun(cursor, definition.newRun(cursor, clock)));
                    cursor = schedule.nextAfter(now);
                }
                // The first slot at or after the cutoff: slots are whole seconds.
                case SKIP -> cursor = schedule.nextAfter(cutoff.minusNanos(1));
            }
        }
        while (!cursor.isAfter(now) && runs.size() < MAX_RUNS_PER_ROUND) {
            runs.add(new RecurringRun(cursor, definition.newRun(cursor, clock)));
            cursor = schedule.nextAfter(cursor);
        }
        return new Plan(List.copyOf(runs), cursor, missed);
    }
}
