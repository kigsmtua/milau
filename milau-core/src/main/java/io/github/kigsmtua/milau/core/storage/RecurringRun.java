package io.github.kigsmtua.milau.core.storage;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobState;
import java.time.Instant;
import java.util.Objects;

/**
 * One run the scheduler makes for a recurring job: the slot it is for and the new job.
 *
 * @param slot the slot; storage keeps at most one run per recurring job and slot
 * @param job a new SCHEDULED or ENQUEUED job at version 0, as
 *     {@link io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition#newRun} makes it
 */
public record RecurringRun(Instant slot, Job job) {

    /** Requires a slot and a new job. */
    public RecurringRun {
        Objects.requireNonNull(slot, "slot");
        Objects.requireNonNull(job, "job");
        if (job.version() != 0 || job.history().size() != 1
                || (job.state() != JobState.SCHEDULED && job.state() != JobState.ENQUEUED)) {
            throw new IllegalArgumentException("the run of a recurring job must be a new job: " + job.id());
        }
    }
}
