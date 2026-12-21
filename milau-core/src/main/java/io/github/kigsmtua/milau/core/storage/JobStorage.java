package io.github.kigsmtua.milau.core.storage;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobFailure;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobState;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Where jobs live: the SPI every storage provider implements.
 *
 * <p>The contract, which the conformance suite in {@code milau-test-fixtures} tests:
 *
 * <ul>
 *   <li><b>Optimistic versioning.</b> Every write takes the {@link Job} the caller last read and
 *       succeeds only if the stored job is still at that {@link Job#version()}. The stored job then
 *       moves to the next version. A stale writer gets a {@link JobVersionConflictException} and
 *       nothing changes. Each write returns the stored job; use it for the next write.
 *   <li><b>State moves</b> are applied to the stored job with the methods of {@link Job}, so an
 *       illegal move throws {@link io.github.kigsmtua.milau.core.job.IllegalJobStateTransitionException}
 *       and nothing changes.
 *   <li><b>Leased claims.</b> {@link #claim} is atomic per job: while a job's lease is valid no
 *       other claim takes it, and no two concurrent claims ever take the same job. Once the lease
 *       expires the job can be claimed again.
 *   <li><b>Time</b> comes from the provider's clock, so claims and lease expiry are judged on one
 *       time line.
 *   <li>A missing job makes a write throw {@link JobNotFoundException}.
 *   <li>Implementations are thread-safe.
 * </ul>
 */
public interface JobStorage {

    /**
     * Stores a new job, as made by {@link Job#enqueued} or {@link Job#scheduled}.
     *
     * @param job a job at version 0 with a single state change
     * @return the stored job, at version 1
     * @throws JobAlreadyExistsException if a job with this id exists
     * @throws IllegalArgumentException if the job is not new
     */
    Job create(Job job);

    /**
     * Atomically claims up to {@link ClaimRequest#limit()} claimable jobs from one queue: ENQUEUED
     * jobs, SCHEDULED jobs that are due, and PROCESSING jobs whose lease has expired. Each claimed
     * job is moved with {@link Job#claim}: it becomes PROCESSING with a new lease for the claimer and
     * one more attempt. Jobs are taken in the order they became ready (earliest first), with ties
     * broken by id.
     *
     * @param request the queue, claimer, limit and lease duration
     * @return the claimed jobs, possibly none
     */
    List<Job> claim(ClaimRequest request);

    /**
     * Extends a PROCESSING job's lease to {@code now + leaseDuration}: the worker's heartbeat.
     *
     * <p>A lease that has expired can still be renewed while no other claim has taken the job,
     * because the version check proves nobody did.
     *
     * @param job the job as the lease holder last read it
     * @param leaseDuration how long the renewed lease lasts from now
     * @return the stored job with the new lease
     * @throws JobVersionConflictException if the job changed, for example because another claimer
     *     took it after the lease expired
     * @throws IllegalStateException if the job is not PROCESSING
     */
    Job renewLease(Job job, Duration leaseDuration);

    /**
     * Moves a PROCESSING job to SUCCEEDED and releases its lease.
     *
     * @param job the job as the lease holder last read it
     * @return the stored, succeeded job
     * @throws JobVersionConflictException if the job changed since it was read
     */
    Job complete(Job job);

    /**
     * Moves a PROCESSING job to FAILED and releases its lease. Whether to retry instead is the
     * caller's decision: a retry is a {@link #reschedule}.
     *
     * @param job the job as the lease holder last read it
     * @param failure why the job failed
     * @return the stored, failed job
     * @throws JobVersionConflictException if the job changed since it was read
     */
    Job fail(Job job, JobFailure failure);

    /**
     * Moves a job to SCHEDULED, due at {@code scheduledAt}, and releases any lease. This is how a
     * failed attempt is retried after a back-off and how a SCHEDULED job's due time moves.
     *
     * @param job the job as the caller last read it
     * @param scheduledAt when the job becomes claimable
     * @param reason why, such as {@code retry}
     * @return the stored, scheduled job
     * @throws JobVersionConflictException if the job changed since it was read
     */
    Job reschedule(Job job, Instant scheduledAt, String reason);

    /**
     * Moves a job to ENQUEUED so it is claimable now, and releases any lease: for example to run a
     * failed or deleted job again.
     *
     * @param job the job as the caller last read it
     * @param reason why
     * @return the stored, enqueued job
     * @throws JobVersionConflictException if the job changed since it was read
     */
    Job enqueue(Job job, String reason);

    /**
     * Moves a job to DELETED and releases any lease. The job stays stored, is never claimed and can
     * be restored with {@link #enqueue} or {@link #reschedule}.
     *
     * @param job the job as the caller last read it
     * @param reason why
     * @return the stored, deleted job
     * @throws JobVersionConflictException if the job changed since it was read
     */
    Job delete(Job job, String reason);

    /**
     * Reads a job.
     *
     * @param id the job's id
     * @return the stored job, or empty if there is none
     */
    Optional<Job> find(JobId id);

    /**
     * Reads one page of the jobs in a state, oldest first (by id, which is creation order).
     *
     * @param state the state to list
     * @param page which page
     * @return the page, with the total number of jobs in the state
     */
    Page<Job> findByState(JobState state, PageRequest page);
}
