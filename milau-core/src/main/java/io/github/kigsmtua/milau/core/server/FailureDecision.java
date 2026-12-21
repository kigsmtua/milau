package io.github.kigsmtua.milau.core.server;

import java.time.Duration;
import java.util.Objects;

/**
 * What happens to a job after an attempt failed: it is retried after a delay, or it fails for good.
 * {@link JobFilter#onFailure} makes the decision; {@link RetryFilter} is the filter that decides to
 * retry.
 */
public sealed interface FailureDecision {

    /**
     * Fails the job for good: it moves to FAILED with the error recorded.
     *
     * @return the decision
     */
    static FailureDecision fail() {
        return Fail.INSTANCE;
    }

    /**
     * Retries the job once {@code delay} has passed.
     *
     * @param delay how long to wait before the next attempt; not negative
     * @return the decision
     */
    static FailureDecision retryAfter(Duration delay) {
        return new Retry(delay);
    }

    /**
     * Retry the job: it moves to SCHEDULED, due after {@code delay}.
     *
     * @param delay how long to wait before the next attempt
     */
    record Retry(Duration delay) implements FailureDecision {

        /** Requires a delay that is not negative. */
        public Retry {
            Objects.requireNonNull(delay, "delay");
            if (delay.isNegative()) {
                throw new IllegalArgumentException("delay must not be negative: " + delay);
            }
        }
    }

    /** Fail the job for good. */
    record Fail() implements FailureDecision {

        private static final Fail INSTANCE = new Fail();
    }
}
