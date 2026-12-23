package io.github.kigsmtua.milau.dashboard.api;

import io.github.kigsmtua.milau.core.job.JobProgress;

/**
 * How far a job's latest attempt has got.
 *
 * @param done how much is done, from 0 to {@code total}
 * @param total how much there is to do; 100 for a job that reports a percentage
 * @param percent the same as a whole percentage, rounded down
 * @param at when the job reported it, as an ISO-8601 instant
 */
public record ProgressView(long done, long total, int percent, String at) {

    static ProgressView of(JobProgress progress) {
        return new ProgressView(progress.done(), progress.total(), progress.percent(), progress.at().toString());
    }
}
