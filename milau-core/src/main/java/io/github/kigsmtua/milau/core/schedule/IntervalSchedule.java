package io.github.kigsmtua.milau.core.schedule;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Objects;

/**
 * A schedule that fires every {@code interval}, at whole multiples of the interval since
 * 1970-01-01T00:00:00Z. Anchoring the slots to the epoch, rather than to when the schedule was
 * created, means every server computes the same slots, and an hourly interval fires on the hour
 * (UTC). Time zones and daylight saving time do not affect it.
 *
 * @param interval how far apart the slots are: at least one second, in whole seconds
 */
public record IntervalSchedule(Duration interval) implements Schedule {

    /** Checks the interval. */
    public IntervalSchedule {
        Objects.requireNonNull(interval, "interval");
        if (interval.compareTo(Duration.ofSeconds(1)) < 0) {
            throw new IllegalArgumentException("an interval must be at least one second: " + interval);
        }
        if (interval.getNano() != 0) {
            throw new IllegalArgumentException("an interval must be whole seconds: " + interval);
        }
    }

    /**
     * Parses an ISO-8601 duration such as {@code PT15M} or {@code P1D} (a day of 24 hours).
     *
     * @param text the duration
     * @return the schedule
     * @throws IllegalArgumentException if the text is not a valid interval
     */
    public static IntervalSchedule parse(String text) {
        Objects.requireNonNull(text, "text");
        try {
            return new IntervalSchedule(Duration.parse(text.strip()));
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("invalid interval '" + text
                    + "': expected an ISO-8601 duration such as PT15M", e);
        }
    }

    @Override
    public Instant nextAfter(Instant after) {
        Objects.requireNonNull(after, "after");
        long step = interval.getSeconds();
        long slot = Math.multiplyExact(Math.floorDiv(after.getEpochSecond(), step) + 1, step);
        return Instant.ofEpochSecond(slot);
    }

    /** Returns the interval as an ISO-8601 duration, such as {@code PT15M}. */
    @Override
    public String expression() {
        return interval.toString();
    }

    /** An interval has no time zone. */
    @Override
    public ZoneId zone() {
        return null;
    }

    @Override
    public String toString() {
        return "every " + interval;
    }
}
