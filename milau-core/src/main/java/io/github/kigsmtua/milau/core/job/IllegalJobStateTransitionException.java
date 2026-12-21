package io.github.kigsmtua.milau.core.job;

import java.io.Serial;

/** Thrown when a job is asked to move to a state its current state does not allow. */
public final class IllegalJobStateTransitionException extends IllegalStateException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final transient JobId jobId;

    /** The job's state when the move was refused. */
    private final JobState from;

    /** The state the job was asked to move to. */
    private final JobState to;

    /**
     * Creates the exception.
     *
     * @param jobId the job
     * @param from its current state
     * @param to the state it was asked to move to
     */
    public IllegalJobStateTransitionException(JobId jobId, JobState from, JobState to) {
        super("job " + jobId + " cannot move from " + from + " to " + to);
        this.jobId = jobId;
        this.from = from;
        this.to = to;
    }

    /**
     * Returns the job.
     *
     * @return the job's id, or {@code null} after deserialization
     */
    public JobId jobId() {
        return jobId;
    }

    /**
     * Returns the job's state when the move was refused.
     *
     * @return the current state
     */
    public JobState from() {
        return from;
    }

    /**
     * Returns the state the job was asked to move to.
     *
     * @return the refused target state
     */
    public JobState to() {
        return to;
    }
}
