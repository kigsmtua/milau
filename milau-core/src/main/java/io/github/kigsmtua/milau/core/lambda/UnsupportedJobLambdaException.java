package io.github.kigsmtua.milau.core.lambda;

import java.io.Serial;

/**
 * Thrown when a job is created from a lambda Milau cannot store: one that is not a single method
 * call, or whose arguments are not captured variables, constants or fields of them, or cannot be
 * written as JSON and read back. The message says what was found and how to fix it.
 */
public final class UnsupportedJobLambdaException extends IllegalArgumentException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what is wrong with the lambda
     */
    public UnsupportedJobLambdaException(String message) {
        super(message);
    }

    /**
     * Creates the exception with a cause.
     *
     * @param message what is wrong with the lambda
     * @param cause the underlying failure
     */
    public UnsupportedJobLambdaException(String message, Throwable cause) {
        super(message, cause);
    }
}
