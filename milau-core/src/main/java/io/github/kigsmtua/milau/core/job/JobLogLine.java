package io.github.kigsmtua.milau.core.job;

import java.time.Instant;
import java.util.Objects;

/**
 * One line a running job wrote to its log.
 *
 * <p>Storage numbers a job's lines 1, 2, 3 and so on as it stores them, across all of the job's
 * attempts, and keeps the latest {@value JobConstraints#MAX_LOG_LINES}. So when the oldest line kept
 * has sequence {@code n}, the {@code n - 1} lines before it were dropped.
 *
 * @param sequence the line's number in the job's log, or 0 for a line not stored yet
 * @param attempt the attempt that wrote the line, counting from 1
 * @param at when the line was written, to the microsecond
 * @param level how serious it is
 * @param message the text, possibly of several lines, of at most
 *     {@value JobConstraints#MAX_LOG_MESSAGE_LENGTH} characters
 */
public record JobLogLine(long sequence, int attempt, Instant at, JobLogLevel level, String message) {

    /** What ends a message that was cut to fit. */
    static final String TRUNCATED = "… [truncated]";

    /** Checks every field and truncates the time to microseconds. */
    public JobLogLine {
        if (sequence < 0) {
            throw new IllegalArgumentException("sequence must not be negative: " + sequence);
        }
        if (attempt < 1) {
            throw new IllegalArgumentException("attempt must be at least 1: " + attempt);
        }
        at = Times.normalize(at, "at");
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(message, "message");
        if (message.codePointCount(0, message.length()) > JobConstraints.MAX_LOG_MESSAGE_LENGTH) {
            throw new IllegalArgumentException("a log message has at most "
                    + JobConstraints.MAX_LOG_MESSAGE_LENGTH + " characters");
        }
    }

    /**
     * Makes a line to store from any text. A message longer than
     * {@value JobConstraints#MAX_LOG_MESSAGE_LENGTH} characters is cut and marked as truncated.
     * NUL characters and unpaired surrogates, which not every store can hold, become U+FFFD.
     *
     * @param attempt the attempt that writes the line, counting from 1
     * @param at when it is written
     * @param level how serious it is
     * @param message the text
     * @return a line with sequence 0
     */
    public static JobLogLine of(int attempt, Instant at, JobLogLevel level, String message) {
        return new JobLogLine(0, attempt, at, level, storable(Objects.requireNonNull(message, "message")));
    }

    /**
     * Returns this line with its number in the job's log.
     *
     * @param newSequence the number storage gave it
     * @return the numbered line
     */
    public JobLogLine withSequence(long newSequence) {
        return new JobLogLine(newSequence, attempt, at, level, message);
    }

    private static String storable(String message) {
        int limit = JobConstraints.MAX_LOG_MESSAGE_LENGTH;
        // Only the start of a huge message is looked at; a code point is at most two chars.
        if (message.length() > limit && message.codePointCount(0, Math.min(message.length(), 2 * limit + 2)) > limit) {
            int kept = limit - TRUNCATED.codePointCount(0, TRUNCATED.length());
            message = message.substring(0, message.offsetByCodePoints(0, kept)) + TRUNCATED;
        }
        if (message.chars().noneMatch(c -> c == 0 || Character.isSurrogate((char) c))) {
            return message;
        }
        return message.codePoints()
                .map(c -> c == 0 || c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE ? 0xFFFD : c)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                .toString();
    }
}
