package io.github.kigsmtua.milau.core.storage;

import io.github.kigsmtua.milau.core.job.JobId;
import java.io.Serial;

/** Thrown when {@link JobStorage#create} is given an id the storage already holds. */
public final class JobAlreadyExistsException extends JobStorageException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final transient JobId jobId;

    /**
     * Creates the exception.
     *
     * @param jobId the id that is already taken
     */
    public JobAlreadyExistsException(JobId jobId) {
        super("job " + jobId + " already exists");
        this.jobId = jobId;
    }

    /**
     * Returns the id that is already taken.
     *
     * @return the id, or {@code null} after deserialization
     */
    public JobId jobId() {
        return jobId;
    }
}
