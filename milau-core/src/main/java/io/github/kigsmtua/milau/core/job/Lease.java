package io.github.kigsmtua.milau.core.job;

import java.time.Instant;

/**
 * A worker's time-limited claim on a {@link JobState#PROCESSING} job.
 *
 * <p>While the lease is valid no other worker can claim the job. Once it expires the job can be
 * claimed again, so a crashed worker's job is not lost.
 *
 * @param owner the worker that holds the lease
 * @param expiresAt the instant the lease ends; it is valid strictly before this instant
 */
public record Lease(String owner, Instant expiresAt) {

    /** Validates the owner and keeps the expiry to the microsecond. */
    public Lease {
        JobConstraints.requireOwner(owner);
        expiresAt = Times.normalize(expiresAt, "expiresAt");
    }

    /**
     * Tells whether the lease has run out.
     *
     * @param now the current time
     * @return {@code true} if {@code now} is at or after {@link #expiresAt()}
     */
    public boolean isExpiredAt(Instant now) {
        return !now.isBefore(expiresAt);
    }
}
