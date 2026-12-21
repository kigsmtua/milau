package io.github.kigsmtua.milau.core.storage;

import io.github.kigsmtua.milau.core.job.JobId;
import java.io.Serial;

/**
 * Thrown when a write is based on a version of the job that is no longer the stored one: someone
 * else changed the job since the writer read it. The write is refused rather than overwriting that
 * change; read the job again and decide afresh.
 */
public final class JobVersionConflictException extends JobStorageException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final transient JobId jobId;

    /** The version the writer based its write on. */
    private final long expectedVersion;

    /** The version the storage holds. */
    private final long actualVersion;

    /**
     * Creates the exception.
     *
     * @param jobId the job
     * @param expectedVersion the version the writer based its write on
     * @param actualVersion the version the storage holds
     */
    public JobVersionConflictException(JobId jobId, long expectedVersion, long actualVersion) {
        super("job " + jobId + " is at version " + actualVersion + ", not " + expectedVersion
                + "; it changed since it was read");
        this.jobId = jobId;
        this.expectedVersion = expectedVersion;
        this.actualVersion = actualVersion;
    }

    /**
     * Returns the job.
     *
     * @return the id, or {@code null} after deserialization
     */
    public JobId jobId() {
        return jobId;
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
