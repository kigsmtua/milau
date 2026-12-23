package io.github.kigsmtua.milau.core.job;

import java.time.Instant;

/**
 * How far a running job has got: {@code done} of {@code total} units of work, whatever the job counts.
 * A job that only knows a percentage reports it as {@code done} of 100.
 *
 * @param run the {@linkplain Job#run run} of the job that reported it, counting from 1
 * @param done how much is done, from 0 to {@code total}
 * @param total how much there is to do; not negative
 * @param at when it was reported, to the microsecond
 */
public record JobProgress(int run, long done, long total, Instant at) {

    /** Checks every field and truncates the time to microseconds. */
    public JobProgress {
        if (run < 1) {
            throw new IllegalArgumentException("run must be at least 1: " + run);
        }
        if (done < 0 || done > total) {
            throw new IllegalArgumentException("progress must be from 0 to its total, got " + done + " of " + total);
        }
        at = Times.normalize(at, "at");
    }

    /**
     * Returns the progress as a whole percentage, rounded down, so it is 100 only when everything is
     * done. A job with nothing to do is at 100.
     *
     * @return the percentage, from 0 to 100
     */
    public int percent() {
        return done == total ? 100 : (int) Math.min(99, Math.floor(100.0 * done / total));
    }
}
