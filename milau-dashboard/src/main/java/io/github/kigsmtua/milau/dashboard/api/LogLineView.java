package io.github.kigsmtua.milau.dashboard.api;

import io.github.kigsmtua.milau.core.job.JobLogLine;

/**
 * One line of a job's log.
 *
 * @param sequence the line's number, counting every line the job ever wrote from 1
 * @param attempt the attempt that wrote it, counting from 1
 * @param at when, as an ISO-8601 instant
 * @param level {@code DEBUG}, {@code INFO}, {@code WARN} or {@code ERROR}
 * @param message the text, possibly of several lines
 */
public record LogLineView(long sequence, int attempt, String at, String level, String message) {

    static LogLineView of(JobLogLine line) {
        return new LogLineView(
                line.sequence(), line.attempt(), line.at().toString(), line.level().name(), line.message());
    }
}
