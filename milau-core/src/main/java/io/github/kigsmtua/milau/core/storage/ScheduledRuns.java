package io.github.kigsmtua.milau.core.storage;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.recurring.RecurringJob;
import java.util.List;
import java.util.Objects;

/**
 * What {@link RecurringJobStorage#scheduleRecurringRuns} stored.
 *
 * @param recurringJob the recurring job as stored, with its new next run
 * @param created the runs created, at version 1; a run whose slot already had one is left out
 */
public record ScheduledRuns(RecurringJob recurringJob, List<Job> created) {

    /** Requires both and copies the list. */
    public ScheduledRuns {
        Objects.requireNonNull(recurringJob, "recurringJob");
        created = List.copyOf(Objects.requireNonNull(created, "created"));
    }
}
