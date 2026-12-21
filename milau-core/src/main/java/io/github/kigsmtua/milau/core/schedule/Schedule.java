package io.github.kigsmtua.milau.core.schedule;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Objects;

/**
 * When a recurring job runs: a {@link CronSchedule} in a time zone, or an {@link IntervalSchedule}.
 *
 * <pre>{@code
 * Schedule weekdays = Schedule.cron("0 9 * * MON-FRI", ZoneId.of("Africa/Nairobi"));
 * Schedule often = Schedule.every(Duration.ofMinutes(15));
 * }</pre>
 *
 * <p>Each schedule is a sequence of <em>slots</em>: the instants it fires at. A slot is always a
 * whole second. Every server computes the same slots from the same schedule, which is how a run is
 * created exactly once per slot. Immutable and thread-safe.
 */
public sealed interface Schedule permits CronSchedule, IntervalSchedule {

    /**
     * Returns the first slot strictly after {@code after}.
     *
     * @param after the instant to search from
     * @return the next slot, a whole second
     */
    Instant nextAfter(Instant after);

    /**
     * Returns the schedule's text: a cron expression, or an ISO-8601 duration such as {@code PT15M}.
     * {@link #parse} reads it back.
     *
     * @return the expression
     */
    String expression();

    /**
     * Returns the time zone the schedule is read in. An interval schedule has none.
     *
     * @return the zone, or {@code null} for an interval schedule
     */
    ZoneId zone();

    /**
     * Parses a cron expression read in UTC.
     *
     * @param expression a cron expression with five or six fields, or a macro such as {@code @daily}
     * @return the schedule
     * @throws IllegalArgumentException if the expression is invalid or never fires
     */
    static CronSchedule cron(String expression) {
        return new CronSchedule(expression, ZoneOffset.UTC);
    }

    /**
     * Parses a cron expression read in a time zone.
     *
     * @param expression a cron expression with five or six fields, or a macro such as {@code @daily}
     * @param zone the zone whose wall-clock times the expression names
     * @return the schedule
     * @throws IllegalArgumentException if the expression is invalid or never fires
     */
    static CronSchedule cron(String expression, ZoneId zone) {
        return new CronSchedule(expression, zone);
    }

    /**
     * Makes a schedule that fires every {@code interval}, at whole multiples of it since
     * 1970-01-01T00:00:00Z.
     *
     * @param interval at least one second, in whole seconds
     * @return the schedule
     * @throws IllegalArgumentException if the interval is shorter than a second or not whole seconds
     */
    static IntervalSchedule every(Duration interval) {
        return new IntervalSchedule(interval);
    }

    /**
     * Reads a schedule from its {@link #expression()} and {@link #zone()}: an ISO-8601 duration
     * (starting with {@code P}) is an interval, anything else a cron expression.
     *
     * @param expression the expression
     * @param zone the zone of a cron expression; {@code null} means UTC. An interval must have none.
     * @return the schedule
     * @throws IllegalArgumentException if the expression is invalid, or an interval has a zone
     */
    static Schedule parse(String expression, ZoneId zone) {
        Objects.requireNonNull(expression, "expression");
        String trimmed = expression.strip();
        if (!trimmed.isEmpty() && (trimmed.charAt(0) == 'P' || trimmed.charAt(0) == 'p')) {
            if (zone != null) {
                throw new IllegalArgumentException("an interval schedule has no time zone: " + expression);
            }
            return IntervalSchedule.parse(trimmed);
        }
        return new CronSchedule(trimmed, zone == null ? ZoneOffset.UTC : zone);
    }
}
