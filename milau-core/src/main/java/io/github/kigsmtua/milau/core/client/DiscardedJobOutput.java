package io.github.kigsmtua.milau.core.client;

import io.github.kigsmtua.milau.core.job.JobLogLevel;

/** The output of a job that runs outside a background job server: nothing is kept. */
enum DiscardedJobOutput implements JobOutput {

    INSTANCE;

    @Override
    public void log(JobLogLevel level, String message) {
    }

    @Override
    public void progress(long done, long total) {
    }
}
