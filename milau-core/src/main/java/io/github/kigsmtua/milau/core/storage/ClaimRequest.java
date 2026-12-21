package io.github.kigsmtua.milau.core.storage;

import io.github.kigsmtua.milau.core.job.JobConstraints;
import java.time.Duration;
import java.util.Objects;

/**
 * Asks a {@link JobStorage} for up to {@code limit} claimable jobs from one queue.
 *
 * @param queue the queue to claim from
 * @param owner the claiming worker; it becomes the owner of each job's lease
 * @param limit the most jobs to claim, from 1 to {@value #MAX_LIMIT}
 * @param leaseDuration how long each lease lasts before the job can be claimed again
 */
public record ClaimRequest(String queue, String owner, int limit, Duration leaseDuration) {

    /** The most jobs one claim can take. */
    public static final int MAX_LIMIT = 1000;

    /** Validates the request. */
    public ClaimRequest {
        JobConstraints.requireQueue(queue);
        JobConstraints.requireOwner(owner);
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException(
                    "limit must be between 1 and " + MAX_LIMIT + ", got " + limit);
        }
        Objects.requireNonNull(leaseDuration, "leaseDuration");
        if (leaseDuration.isNegative() || leaseDuration.isZero()) {
            throw new IllegalArgumentException("leaseDuration must be positive: " + leaseDuration);
        }
    }
}
