package io.github.kigsmtua.milau.core.storage;

import java.io.Serial;

/**
 * Thrown when a write to a recurring job is based on a version that is no longer the stored one:
 * someone changed the recurring job, or another scheduler scheduled it, since the writer read it.
 * Nothing is stored; read it again and decide afresh.
 */
public final class RecurringJobVersionConflictException extends JobStorageException {

    @Serial
    private static final long serialVersionUID = 1L;

    /** The recurring job. */
    private final String recurringJobId;

    /** The version the writer based its write on. */
    private final long expectedVersion;

    /** The version the storage holds. */
    private final long actualVersion;

    /**
     * Creates the exception.
     *
     * @param recurringJobId the recurring job
     * @param expectedVersion the version the writer based its write on
     * @param actualVersion the version the storage holds
     */
    public RecurringJobVersionConflictException(String recurringJobId, long expectedVersion, long actualVersion) {
        super("recurring job " + recurringJobId + " is at version " + actualVersion + ", not " + expectedVersion
                + "; it changed since it was read");
        this.recurringJobId = recurringJobId;
        this.expectedVersion = expectedVersion;
        this.actualVersion = actualVersion;
    }

    /**
     * Returns the recurring job.
     *
     * @return its id
     */
    public String recurringJobId() {
        return recurringJobId;
    }

    /**
     * Returns the version the writer based its write on.
     *
     * @return the stale version
     */
    public long expectedVersion() {
        return expectedVersion;
    }

    /**
     * Returns the version the storage holds.
     *
     * @return the current version
     */
    public long actualVersion() {
        return actualVersion;
    }
}
