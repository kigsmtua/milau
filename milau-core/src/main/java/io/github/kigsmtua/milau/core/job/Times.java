package io.github.kigsmtua.milau.core.job;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/** Timestamp handling shared by the job model. */
final class Times {

    private Times() {
    }

    /**
     * Truncates to microseconds, the finest precision every planned storage provider keeps, so a job
     * read back from any store equals the job that was written.
     */
    static Instant normalize(Instant instant, String name) {
        return Objects.requireNonNull(instant, name).truncatedTo(ChronoUnit.MICROS);
    }
}
