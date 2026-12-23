package io.github.kigsmtua.milau.core.storage;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobFailure;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobLogLine;
import io.github.kigsmtua.milau.core.job.JobProgress;
import io.github.kigsmtua.milau.core.job.JobState;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Where jobs live, and how background job servers coordinate: the SPI every storage provider
 * implements.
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
 *   <li><b>One master.</b> {@link #acquireMaster} is atomic: at most one server holds a valid
 *       master lease at any time.
 *   <li><b>Logs and progress</b> are kept beside the job, not in it: writing them neither checks nor
 *       changes the job's version, so a job can log while its lease is renewed. They are bounded, and
 *       go when the job is purged.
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
     * Stores many new jobs in one call: every job, or none. A provider stores them in as few round
     * trips as it can, such as one batched insert, which makes this much faster than calling
     * {@link #create} once per job.
     *
     * @param jobs new jobs, each at version 0 with a single state change, with distinct ids; possibly
     *     none
     * @return the stored jobs, at version 1, in the order given
     * @throws JobAlreadyExistsException if a job with one of the ids exists; nothing is stored
     * @throws IllegalArgumentException if a job is not new or two jobs share an id; nothing is stored
     */
    List<Job> createAll(List<Job> jobs);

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
     * Hands a PROCESSING job back without counting its attempt, with {@link Job#release}: it moves to
     * ENQUEUED, its lease is released and the attempt its claim counted is taken back, so the next
     * claim starts the same attempt again. A server calls it for a job it stopped because the server
     * shuts down.
     *
     * @param job the job as the lease holder last read it
     * @param reason why
     * @return the stored, enqueued job
     * @throws JobVersionConflictException if the job changed since it was read
     * @throws IllegalStateException if the job is not PROCESSING
     */
    Job release(Job job, String reason);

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

    /**
     * Reads the PROCESSING jobs whose lease has expired: jobs whose worker stopped heartbeating,
     * most likely because it crashed. Oldest expiry first, ties broken by id.
     *
     * @param limit the most jobs to return, from 1 to {@link PageRequest#MAX_LIMIT}
     * @return the jobs, possibly none
     */
    List<Job> findExpiredLeases(int limit);

    /**
     * Removes jobs for good: up to {@code limit} jobs in {@code state} whose last state change is at
     * least {@code olderThan} ago, with their logs and progress. This is retention, not a state move; a
     * removed job is gone.
     *
     * @param state {@link JobState#SUCCEEDED}, {@link JobState#FAILED} or {@link JobState#DELETED}
     * @param olderThan how long ago the job must have entered its state; not negative
     * @param limit the most jobs to remove, from 1 to {@link PageRequest#MAX_LIMIT}
     * @return how many jobs were removed
     * @throws IllegalArgumentException if {@code state} is one a job can still run from
     */
    int purge(JobState state, Duration olderThan, int limit);

    // ---------------------------------------------------------------- logs and progress

    /**
     * Adds lines to the end of a job's log, numbering them on from the last line ever added. The job
     * keeps its latest {@value io.github.kigsmtua.milau.core.job.JobConstraints#MAX_LOG_LINES} lines;
     * older ones are dropped. The call is atomic: concurrent calls for one job neither share numbers
     * nor interleave their lines.
     *
     * @param id the job's id
     * @param lines the lines, oldest first, at most
     *     {@value io.github.kigsmtua.milau.core.job.JobConstraints#MAX_LOG_LINES}; their sequence is
     *     ignored
     * @throws JobNotFoundException if there is no such job
     * @throws IllegalArgumentException if there are too many lines
     */
    void appendLog(JobId id, List<JobLogLine> lines);

    /**
     * Reads a job's log, oldest line first.
     *
     * @param id the job's id
     * @param afterSequence reads only lines numbered higher; 0 reads from the oldest line kept
     * @param limit the most lines to return, from 1 to {@link PageRequest#MAX_LIMIT}
     * @return the lines with their sequence; none if the job has no such lines or does not exist
     */
    List<JobLogLine> findLog(JobId id, long afterSequence, int limit);

    /**
     * Stores a job's progress in place of what was stored before. Progress of an earlier
     * {@linkplain Job#run run} than the one stored is ignored, so a worker that lost the job cannot
     * overwrite its successor's.
     *
     * @param id the job's id
     * @param progress the progress
     * @throws JobNotFoundException if there is no such job
     */
    void saveProgress(JobId id, JobProgress progress);

    /**
     * Reads the progress a job last reported, whichever run reported it.
     *
     * @param id the job's id
     * @return the progress, or empty if the job reported none or does not exist
     */
    Optional<JobProgress> findProgress(JobId id);

    // ---------------------------------------------------------------- background job servers

    /**
     * Records a server's heartbeat: stores the server if it is new, otherwise replaces what it
     * announced and moves its last heartbeat to now.
     *
     * @param server what the server announces
     * @return the server as stored
     */
    ServerStatus heartbeat(ServerInfo server);

    /**
     * Reads every known server, the one storage first heard from first, ties broken by id.
     *
     * @return the servers, possibly none
     */
    List<ServerStatus> findServers();

    /**
     * Forgets a server, as it does when it shuts down.
     *
     * @param serverId the server's id
     * @return {@code true} if the server was known
     */
    boolean removeServer(String serverId);

    /**
     * Forgets every server whose last heartbeat is at least {@code timeout} ago.
     *
     * @param timeout how long a server may stay silent; positive
     * @return how many servers were forgotten
     */
    int removeServersSilentFor(Duration timeout);

    /**
     * Tries to become, or stay, the master: the one server that runs cluster-wide maintenance. The
     * master holds a lease like a job's. The call succeeds if there is no master, if
     * {@code serverId} is the master already (its lease is then renewed), or if the master's lease
     * has expired. At most one server holds a valid master lease at any time.
     *
     * @param serverId the server that asks
     * @param leaseDuration how long the master lease lasts from now; positive
     * @return {@code true} if {@code serverId} holds the master lease when the call returns
     */
    boolean acquireMaster(String serverId, Duration leaseDuration);

    /**
     * Gives up the master lease if {@code serverId} holds it, so another server can take over at
     * once. Does nothing otherwise.
     *
     * @param serverId the server that gives up
     */
    void releaseMaster(String serverId);
}
