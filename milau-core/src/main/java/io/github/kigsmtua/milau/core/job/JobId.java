package io.github.kigsmtua.milau.core.job;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A job's identity: an RFC 9562 version 7 UUID, so ids sort by creation time.
 *
 * <p>Ordering compares the UUID as an unsigned 128-bit number, which for version 7 ids is creation
 * order (ids made in the same JVM are strictly increasing).
 *
 * @param value the UUID; must be version 7 with the RFC 9562 variant
 */
public record JobId(UUID value) implements Comparable<JobId> {

    /** Validates that {@code value} is a version 7 UUID. */
    public JobId {
        Objects.requireNonNull(value, "value");
        if (value.version() != 7 || value.variant() != 2) {
            throw new IllegalArgumentException("job id must be a UUIDv7: " + value);
        }
    }

    /**
     * Makes a new id stamped with the current system time.
     *
     * @return a new, unique id
     */
    public static JobId newId() {
        return newId(Clock.systemUTC());
    }

    /**
     * Makes a new id stamped with the time of {@code clock}.
     *
     * @param clock the clock whose current millisecond goes into the id
     * @return a new, unique id
     */
    public static JobId newId(Clock clock) {
        return new JobId(UuidV7.next(clock.millis()));
    }

    /**
     * Parses the canonical string form of a UUIDv7.
     *
     * @param text a UUID such as {@code 019b4f8e-7c1a-7a3e-9f00-2c5d0e6b1a42}
     * @return the id
     * @throws IllegalArgumentException if {@code text} is not a UUIDv7
     */
    public static JobId parse(String text) {
        return new JobId(UUID.fromString(text));
    }

    /**
     * Returns the creation time encoded in the id, to the millisecond.
     *
     * @return the id's timestamp
     */
    public Instant timestamp() {
        return Instant.ofEpochMilli(UuidV7.timestampMillis(value));
    }

    @Override
    public int compareTo(JobId other) {
        int byHigh = Long.compareUnsigned(
                value.getMostSignificantBits(), other.value.getMostSignificantBits());
        return byHigh != 0
                ? byHigh
                : Long.compareUnsigned(
                        value.getLeastSignificantBits(), other.value.getLeastSignificantBits());
    }

    /** Returns the canonical UUID string. */
    @Override
    public String toString() {
        return value.toString();
    }
}
