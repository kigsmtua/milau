package io.github.kigsmtua.milau.dashboard.api;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.StateChange;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import java.util.List;

/**
 * A job as a list shows it.
 *
 * @param id the job's UUIDv7 id
 * @param name its human-readable name
 * @param type its logical job type
 * @param queue the queue it is claimed from
 * @param state its current state's name
 * @param labels its labels
 * @param attempt how many times it has been claimed to run
 * @param maxRetries how many times a failed attempt may be retried
 * @param createdAt when it was created, as an ISO-8601 instant
 * @param updatedAt when it moved into its current state, as an ISO-8601 instant
 * @param scheduledAt when a SCHEDULED job becomes claimable, otherwise {@code null}
 * @param owner the worker running a PROCESSING job, otherwise {@code null}
 * @param failure why a FAILED job failed, without the details, otherwise {@code null}
 * @param recurringJobId the recurring job that made this job, or {@code null}
 */
public record JobSummary(
        String id,
        String name,
        String type,
        String queue,
        String state,
        List<String> labels,
        int attempt,
        int maxRetries,
        String createdAt,
        String updatedAt,
        String scheduledAt,
        String owner,
        FailureView failure,
        String recurringJobId) {

    static JobSummary of(Job job) {
        StateChange current = job.current();
        return new JobSummary(
                job.id().toString(),
                job.name(),
                job.type(),
                job.queue(),
                job.state().name(),
                job.labels(),
                job.attempt(),
                job.maxRetries(),
                job.createdAt().toString(),
                job.updatedAt().toString(),
                current instanceof StateChange.Scheduled s ? s.scheduledAt().toString() : null,
                current instanceof StateChange.Processing p ? p.owner() : null,
                current instanceof StateChange.Failed f ? FailureView.brief(f.failure()) : null,
                job.metadata().get(RecurringJobDefinition.RECURRING_JOB_ID_METADATA));
    }
}
