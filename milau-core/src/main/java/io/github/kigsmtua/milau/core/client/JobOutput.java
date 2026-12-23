package io.github.kigsmtua.milau.core.client;

import io.github.kigsmtua.milau.core.job.JobLogLevel;

/**
 * Where a running job's log lines and progress go. A background job server stores them with the job;
 * a test can pass its own to {@link JobContext#withOutput} to see what a handler writes.
 *
 * <p>Job code uses {@link JobContext#logger()} and {@link JobContext#progress(long, long)} instead of
 * calling this directly. Implementations are thread-safe and never fail the job that calls them.
 */
public interface JobOutput {

    /**
     * Adds a line to the job's log.
     *
     * @param level how serious it is
     * @param message the text
     */
    void log(JobLogLevel level, String message);

    /**
     * Replaces the job's progress.
     *
     * @param done how much is done, from 0 to {@code total}
     * @param total how much there is to do
     */
    void progress(long done, long total);

    /**
     * Returns an output that discards everything.
     *
     * @return the same output every time
     */
    static JobOutput none() {
        return DiscardedJobOutput.INSTANCE;
    }
}
