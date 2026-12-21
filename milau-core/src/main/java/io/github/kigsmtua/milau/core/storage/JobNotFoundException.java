package io.github.kigsmtua.milau.core.storage;

import io.github.kigsmtua.milau.core.job.JobId;
import java.io.Serial;

/** Thrown when a write names a job the storage does not hold. */
public final class JobNotFoundException extends JobStorageException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final transient JobId jobId;

    /**
     * Creates the exception.
     *
     * @param jobId the missing job
     */
    public JobNotFoundException(JobId jobId) {
        super("job " + jobId + " does not exist");
        this.jobId = jobId;
    }

    /**
     * Returns the missing job's id.
     *
     * @return the id, or {@code null} after deserialization
     */
    public JobId jobId() {
        return jobId;
    }
}
