package io.github.kigsmtua.milau.core.storage;

import java.io.Serial;

/** Thrown when a recurring job that is not stored is written, or triggered. */
public final class RecurringJobNotFoundException extends JobStorageException {

    @Serial
    private static final long serialVersionUID = 1L;

    /** The id no recurring job has. */
    private final String recurringJobId;

    /**
     * Creates the exception.
     *
     * @param recurringJobId the id no recurring job has
     */
    public RecurringJobNotFoundException(String recurringJobId) {
        super("recurring job " + recurringJobId + " does not exist");
        this.recurringJobId = recurringJobId;
    }

    /**
     * Returns the id no recurring job has.
     *
     * @return the id
     */
    public String recurringJobId() {
        return recurringJobId;
    }
}
