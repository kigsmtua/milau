package io.github.kigsmtua.milau.core.job;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Objects;

/**
 * Why a job attempt failed, in language-neutral terms.
 *
 * @param type the error's type, such as a Java exception class name
 * @param message the error message; empty when there is none
 * @param details further detail, such as a stack trace; empty when there is none
 */
public record JobFailure(String type, String message, String details) {

    /** Requires a non-blank type and non-null message and details. */
    public JobFailure {
        Objects.requireNonNull(type, "type");
        if (type.isBlank()) {
            throw new IllegalArgumentException("type must not be blank");
        }
        Objects.requireNonNull(message, "message");
        Objects.requireNonNull(details, "details");
    }

    /**
     * Describes a Java exception, with its stack trace as the details.
     *
     * @param error the exception
     * @return the failure
     */
    public static JobFailure of(Throwable error) {
        var stackTrace = new StringWriter();
        error.printStackTrace(new PrintWriter(stackTrace));
        return new JobFailure(
                error.getClass().getName(),
                Objects.requireNonNullElse(error.getMessage(), ""),
                stackTrace.toString());
    }
}
