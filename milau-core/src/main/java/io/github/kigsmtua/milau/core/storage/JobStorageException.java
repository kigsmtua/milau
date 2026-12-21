package io.github.kigsmtua.milau.core.storage;

import java.io.Serial;

/** The base of every exception a {@link JobStorage} throws for a refused write or read. */
public class JobStorageException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     */
    public JobStorageException(String message) {
        super(message);
    }

    /**
     * Creates the exception with a cause, such as a driver error.
     *
     * @param message what went wrong
     * @param cause the underlying error
     */
    public JobStorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
