package io.github.kigsmtua.milau.core.client;

/**
 * Changes the options of the jobs a {@link JobClient} creates, for example to add the current trace
 * context to their metadata. Add one with {@link JobClient#withFilter}. Implementations must be
 * thread-safe.
 *
 * <p>It applies to every job the client creates, once per job. Recurring jobs are not created by a
 * {@link JobClient}, so neither they nor their runs pass through it.
 */
@FunctionalInterface
public interface JobClientFilter {

    /**
     * Runs on the calling thread just before a job is created. An exception thrown here reaches the
     * caller, and the job is not created.
     *
     * @param type the job type
     * @param options the options the caller asked for, as earlier filters changed them
     * @return the options to create the job with; return {@code options} to leave them unchanged
     */
    JobOptions beforeCreate(String type, JobOptions options);
}
