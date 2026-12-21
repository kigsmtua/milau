package io.github.kigsmtua.milau.dashboard.api;

/**
 * The run that triggering a recurring job made.
 *
 * @param recurringJobId the recurring job's id
 * @param jobId the new ENQUEUED job's id
 */
public record TriggeredRun(String recurringJobId, String jobId) {
}
