package io.github.kigsmtua.milau.dashboard.api;

import java.io.Serial;
import java.util.Objects;

/**
 * Thrown when the dashboard API refuses a request. {@link #reason()} says which way, so a transport
 * can answer with the matching status, such as HTTP 404 for {@link Reason#NOT_FOUND}.
 */
public final class DashboardApiException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /** Why a request was refused. */
    public enum Reason {

        /** The request is malformed, such as a job id that is not a UUIDv7. HTTP 400. */
        BAD_REQUEST(400),

        /** The dashboard is read-only. HTTP 403. */
        READ_ONLY(403),

        /** The job or recurring job does not exist, or the storage keeps no recurring jobs. HTTP 404. */
        NOT_FOUND(404),

        /** The job's state does not allow the change, or it kept changing while the change was tried. HTTP 409. */
        CONFLICT(409);

        /** The HTTP status a transport answers with. */
        private final int httpStatus;

        Reason(int httpStatus) {
            this.httpStatus = httpStatus;
        }

        /**
         * Returns the HTTP status a transport answers with.
         *
         * @return the status code
         */
        public int httpStatus() {
            return httpStatus;
        }
    }

    /** Why the request was refused. */
    private final Reason reason;

    /**
     * Creates the exception.
     *
     * @param reason why the request was refused
     * @param message what to tell the user
     */
    public DashboardApiException(Reason reason, String message) {
        super(message);
        this.reason = Objects.requireNonNull(reason, "reason");
    }

    /**
     * Returns why the request was refused.
     *
     * @return the reason
     */
    public Reason reason() {
        return reason;
    }
}
