package io.github.kigsmtua.milau.core.storage;

import io.github.kigsmtua.milau.core.recurring.RecurringJob;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * The storage SPI extension for recurring jobs: a {@link JobStorage} that also keeps recurring jobs
 * and the runs the scheduler makes of them.
 *
 * <p>The contract, which {@code RecurringJobStorageConformanceTest} in {@code milau-test-fixtures}
 * tests, on top of {@link JobStorage}'s:
 *
 * <ul>
 *   <li><b>Save by id.</b> {@link #saveRecurringJob} creates or updates a recurring job by its id,
 *       through {@link RecurringJob#create} and {@link RecurringJob#update}. Saving an equal
 *       definition again changes nothing, not even the version.
 *   <li><b>One run per slot.</b> Storage holds at most one run per recurring job id and slot, so a
 *       slot is never run twice, however many schedulers race for it.
 *   <li><b>Optimistic versioning.</b> {@link #scheduleRecurringRuns} succeeds only if the recurring
 *       job is still at the version the scheduler read; otherwise nothing is stored.
 *   <li>Deleting a recurring job keeps the runs already made.
 * </ul>
 */
public interface RecurringJobStorage extends JobStorage {

    /**
     * Creates a recurring job, or updates the one with the same id. A new one is due at its
     * schedule's first slot after now, by the provider's clock. An update applies
     * {@link RecurringJob#update}: an equal definition leaves the stored recurring job untouched, a
     * changed one moves it to the next version.
     *
     * @param definition what runs and when
     * @return the recurring job as stored
     */
    RecurringJob saveRecurringJob(RecurringJobDefinition definition);

    /**
     * Reads a recurring job.
     *
     * @param id its id
     * @return the stored recurring job, or empty if there is none
     */
    Optional<RecurringJob> findRecurringJob(String id);

    /**
     * Reads one page of the recurring jobs, ordered by id.
     *
     * @param page which page
     * @return the page, with the total number of recurring jobs
     */
    Page<RecurringJob> findRecurringJobs(PageRequest page);

    /**
     * Reads the recurring jobs whose next run is due: at or before {@code dueBy}. Earliest next run
     * first, ties broken by id.
     *
     * @param dueBy the time the next run must be due by
     * @param limit the most recurring jobs to return, from 1 to {@link PageRequest#MAX_LIMIT}
     * @return the due recurring jobs, possibly none
     */
    List<RecurringJob> findDueRecurringJobs(Instant dueBy, int limit);

    /**
     * Stores the runs the scheduler made for a recurring job and moves its next run on, in one
     * atomic step. A run whose slot already has a run of the same recurring job is not created.
     *
     * @param recurringJob the recurring job as the scheduler read it
     * @param runs the runs to create, each for a different slot; possibly none
     * @param nextRunAt the recurring job's new next run
     * @return the recurring job as stored, at the next version, and the runs created
     * @throws RecurringJobVersionConflictException if the recurring job changed since it was read;
     *     nothing is stored
     * @throws RecurringJobNotFoundException if the recurring job was deleted; nothing is stored
     * @throws IllegalArgumentException if two runs share a slot; nothing is stored
     */
    ScheduledRuns scheduleRecurringRuns(RecurringJob recurringJob, List<RecurringRun> runs, Instant nextRunAt);

    /**
     * Deletes a recurring job, so no more runs are made. Runs already made are kept.
     *
     * @param id its id
     * @return {@code true} if a recurring job was deleted
     */
    boolean deleteRecurringJob(String id);
}
