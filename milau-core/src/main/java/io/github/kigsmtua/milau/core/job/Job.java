package io.github.kigsmtua.milau.core.job;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * An immutable snapshot of a job: its {@link JobDescriptor}, its state history and the bookkeeping
 * storage needs.
 *
 * <p>Every state move returns a new {@code Job} with one more {@link StateChange} and the same
 * {@link #version()}; the move is checked against {@link JobState}'s transition table and an illegal
 * move throws {@link IllegalJobStateTransitionException}. Storage providers persist a move and give
 * the stored job the next version, which is how a stale writer is detected.
 *
 * @param descriptor what the job runs
 * @param version the storage version: {@code 0} for a job never stored, then one higher on every
 *     write
 * @param attempt how many times the job has been claimed to run, counting from 0; a
 *     {@linkplain #release released} claim is not counted
 * @param history every state the job has been in, oldest first; the last entry is the current state
 * @param lease the worker's lease while the job is {@link JobState#PROCESSING}, otherwise {@code null}
 */
public record Job(
        JobDescriptor descriptor, long version, int attempt, List<StateChange> history, Lease lease) {

    static final String REASON_CREATED = "created";
    static final String REASON_DUE = "scheduled time reached";

    /**
     * How a job whose lease expired is explained when it moves back to ENQUEUED: the whole reason
     * when a claim retakes it, the start of the reason when a server's recovery does.
     */
    public static final String REASON_LEASE_EXPIRED = "lease expired";

    /** Checks that the history is a legal path through the state machine and the lease fits it. */
    public Job {
        Objects.requireNonNull(descriptor, "descriptor");
        if (version < 0) {
            throw new IllegalArgumentException("version must not be negative: " + version);
        }
        if (attempt < 0) {
            throw new IllegalArgumentException("attempt must not be negative: " + attempt);
        }
        history = List.copyOf(Objects.requireNonNull(history, "history"));
        requireLegalHistory(descriptor.id(), history);
        JobState state = history.getLast().state();
        if ((state == JobState.PROCESSING) != (lease != null)) {
            throw new IllegalArgumentException(
                    "job " + descriptor.id() + " must hold a lease exactly when PROCESSING, state " + state);
        }
        if (state == JobState.PROCESSING && attempt < 1) {
            throw new IllegalArgumentException("a PROCESSING job has attempt >= 1, got " + attempt);
        }
    }

    /**
     * Creates a new job that is ready to be claimed now.
     *
     * @param descriptor what the job runs
     * @return an unsaved {@link JobState#ENQUEUED} job at version 0
     */
    public static Job enqueued(JobDescriptor descriptor) {
        var created = new StateChange.Enqueued(descriptor.createdAt(), REASON_CREATED);
        return new Job(descriptor, 0, 0, List.of(created), null);
    }

    /**
     * Creates a new job that becomes claimable at {@code scheduledAt}.
     *
     * @param descriptor what the job runs
     * @param scheduledAt when the job becomes claimable
     * @return an unsaved {@link JobState#SCHEDULED} job at version 0
     */
    public static Job scheduled(JobDescriptor descriptor, Instant scheduledAt) {
        var created = new StateChange.Scheduled(descriptor.createdAt(), scheduledAt, REASON_CREATED);
        return new Job(descriptor, 0, 0, List.of(created), null);
    }

    /**
     * Returns the job's id.
     *
     * @return the id
     */
    public JobId id() {
        return descriptor.id();
    }

    /**
     * Returns the logical job type.
     *
     * @return the type
     */
    public String type() {
        return descriptor.type();
    }

    /**
     * Returns the queue the job is claimed from.
     *
     * @return the queue name
     */
    public String queue() {
        return descriptor.queue();
    }

    /**
     * Returns the job's human-readable name.
     *
     * @return the name
     */
    public String name() {
        return descriptor.name();
    }

    /**
     * Returns the handler's arguments.
     *
     * @return the text of a JSON object
     */
    public String args() {
        return descriptor.args();
    }

    /**
     * Returns the job's labels.
     *
     * @return the labels, without duplicates
     */
    public List<String> labels() {
        return descriptor.labels();
    }

    /**
     * Returns the job's metadata.
     *
     * @return the metadata, sorted by key
     */
    public Map<String, String> metadata() {
        return descriptor.metadata();
    }

    /**
     * Returns how many times a failed job may be retried.
     *
     * @return the retry limit
     */
    public int maxRetries() {
        return descriptor.maxRetries();
    }

    /**
     * Returns when the job was created.
     *
     * @return the creation time
     */
    public Instant createdAt() {
        return descriptor.createdAt();
    }

    /**
     * Returns the latest entry in the history.
     *
     * @return the change that put the job in its current state
     */
    public StateChange current() {
        return history.getLast();
    }

    /**
     * Returns the job's current state.
     *
     * @return the state
     */
    public JobState state() {
        return current().state();
    }

    /**
     * Returns the number of the job's latest run: how many times it has been claimed to run. Unlike
     * {@link #attempt()}, it also counts {@linkplain #release released} claims, so every claim gives the
     * job a new run number, one higher than the last.
     *
     * @return the run, counting from 1, or 0 if the job was never claimed
     */
    public int run() {
        return (int) history.stream().filter(StateChange.Processing.class::isInstance).count();
    }

    /**
     * Returns when the job last changed state.
     *
     * @return the time of the latest state change
     */
    public Instant updatedAt() {
        return current().at();
    }

    /**
     * Returns when the job becomes claimable, if it ever will without another state move: now for an
     * {@link JobState#ENQUEUED} job, its due time when {@link JobState#SCHEDULED}, and its lease
     * expiry when {@link JobState#PROCESSING}.
     *
     * @return the time the job becomes claimable, or empty in a final or deleted state
     */
    public Optional<Instant> readyAt() {
        return switch (current()) {
            case StateChange.Enqueued enqueued -> Optional.of(enqueued.at());
            case StateChange.Scheduled scheduled -> Optional.of(scheduled.scheduledAt());
            case StateChange.Processing _ -> Optional.of(lease.expiresAt());
            case StateChange.Succeeded _, StateChange.Failed _, StateChange.Deleted _ -> Optional.empty();
        };
    }

    /**
     * Tells whether a claim at {@code now} may take this job.
     *
     * @param now the time of the claim
     * @return {@code true} if the job is ready at or before {@code now}
     */
    public boolean isClaimableAt(Instant now) {
        return readyAt().filter(ready -> !ready.isAfter(now)).isPresent();
    }

    /**
     * Moves the job to {@link JobState#ENQUEUED}.
     *
     * @param at the time of the move
     * @param reason why the job is enqueued
     * @return the enqueued job
     * @throws IllegalJobStateTransitionException if the current state cannot move to ENQUEUED
     */
    public Job enqueue(Instant at, String reason) {
        return moveTo(new StateChange.Enqueued(at, reason), attempt, null);
    }

    /**
     * Gives up a {@link JobState#PROCESSING} job without counting its attempt: it moves to
     * {@link JobState#ENQUEUED}, drops its lease and takes back the attempt its claim counted, so the
     * next claim starts the same attempt again. This is how a server that stops a job it was
     * running, because the server shuts down, hands the job back.
     *
     * @param at the time of the move
     * @param reason why the job is released
     * @return the enqueued job, at one attempt less
     * @throws IllegalStateException if the job is not PROCESSING
     */
    public Job release(Instant at, String reason) {
        if (lease == null) {
            throw new IllegalStateException(
                    "job " + id() + " holds no lease to release; its state is " + state());
        }
        return moveTo(new StateChange.Enqueued(at, reason), attempt - 1, null);
    }

    /**
     * Moves the job to {@link JobState#SCHEDULED}.
     *
     * @param at the time of the move
     * @param scheduledAt when the job becomes claimable
     * @param reason why the job is scheduled, such as {@code retry}
     * @return the scheduled job
     * @throws IllegalJobStateTransitionException if the current state cannot move to SCHEDULED
     */
    public Job schedule(Instant at, Instant scheduledAt, String reason) {
        return moveTo(new StateChange.Scheduled(at, scheduledAt, reason), attempt, null);
    }

    /**
     * Moves an {@link JobState#ENQUEUED} job to {@link JobState#PROCESSING} under {@code lease} and
     * counts one more attempt.
     *
     * @param at the time of the claim
     * @param lease the claiming worker's lease
     * @return the processing job
     * @throws IllegalJobStateTransitionException if the job is not ENQUEUED
     */
    public Job startProcessing(Instant at, Lease lease) {
        Objects.requireNonNull(lease, "lease");
        int next = attempt + 1;
        return moveTo(new StateChange.Processing(at, lease.owner(), next), next, lease);
    }

    /**
     * Claims the job for {@code owner} at {@code now}, the way every storage provider does: an
     * ENQUEUED job moves straight to PROCESSING, while a due SCHEDULED job and a PROCESSING job whose
     * lease has expired are first moved to ENQUEUED, so the history records why the job became ready.
     *
     * @param now the time of the claim
     * @param owner the claiming worker
     * @param leaseDuration how long the new lease lasts
     * @return the processing job, holding a lease that expires at {@code now + leaseDuration}
     * @throws IllegalStateException if the job is not claimable at {@code now}
     */
    public Job claim(Instant now, String owner, Duration leaseDuration) {
        if (!isClaimableAt(now)) {
            throw new IllegalStateException("job " + id() + " in state " + state()
                    + " is not claimable at " + now);
        }
        if (leaseDuration.isNegative() || leaseDuration.isZero()) {
            throw new IllegalArgumentException("lease duration must be positive: " + leaseDuration);
        }
        Job ready = switch (state()) {
            case ENQUEUED -> this;
            case SCHEDULED -> enqueue(now, REASON_DUE);
            case PROCESSING -> enqueue(now, REASON_LEASE_EXPIRED);
            case SUCCEEDED, FAILED, DELETED -> throw new IllegalStateException("unreachable: " + state());
        };
        return ready.startProcessing(now, new Lease(owner, now.plus(leaseDuration)));
    }

    /**
     * Gives a {@link JobState#PROCESSING} job's lease a new expiry, without a state move.
     *
     * @param expiresAt the new expiry
     * @return the job with the renewed lease
     * @throws IllegalStateException if the job is not PROCESSING
     */
    public Job renewLease(Instant expiresAt) {
        if (lease == null) {
            throw new IllegalStateException(
                    "job " + id() + " holds no lease to renew; its state is " + state());
        }
        return new Job(descriptor, version, attempt, history, new Lease(lease.owner(), expiresAt));
    }

    /**
     * Moves the job to {@link JobState#SUCCEEDED}.
     *
     * @param at when the job finished
     * @return the succeeded job
     * @throws IllegalJobStateTransitionException if the job is not PROCESSING
     */
    public Job succeed(Instant at) {
        return moveTo(new StateChange.Succeeded(at), attempt, null);
    }

    /**
     * Moves the job to {@link JobState#FAILED}.
     *
     * @param at when the job failed
     * @param failure why it failed
     * @return the failed job
     * @throws IllegalJobStateTransitionException if the job is not PROCESSING
     */
    public Job fail(Instant at, JobFailure failure) {
        return moveTo(new StateChange.Failed(at, failure), attempt, null);
    }

    /**
     * Moves the job to {@link JobState#DELETED}.
     *
     * @param at when the job was deleted
     * @param reason why
     * @return the deleted job
     * @throws IllegalJobStateTransitionException if the job is already DELETED
     */
    public Job delete(Instant at, String reason) {
        return moveTo(new StateChange.Deleted(at, reason), attempt, null);
    }

    /**
     * Returns this job at another storage version. Only storage providers call this.
     *
     * @param newVersion the version the job is stored at
     * @return the same job at {@code newVersion}
     */
    public Job withVersion(long newVersion) {
        return new Job(descriptor, newVersion, attempt, history, lease);
    }

    private Job moveTo(StateChange change, int newAttempt, Lease newLease) {
        JobState from = state();
        if (!from.canTransitionTo(change.state())) {
            throw new IllegalJobStateTransitionException(id(), from, change.state());
        }
        var newHistory = new ArrayList<StateChange>(history.size() + 1);
        newHistory.addAll(history);
        newHistory.add(change);
        return new Job(descriptor, version, newAttempt, newHistory, newLease);
    }

    private static void requireLegalHistory(JobId id, List<StateChange> history) {
        if (history.isEmpty()) {
            throw new IllegalArgumentException("job " + id + " has an empty history");
        }
        JobState first = history.getFirst().state();
        if (!first.isInitial()) {
            throw new IllegalArgumentException("job " + id + " cannot start in state " + first);
        }
        for (int i = 1; i < history.size(); i++) {
            JobState from = history.get(i - 1).state();
            JobState to = history.get(i).state();
            if (!from.canTransitionTo(to)) {
                throw new IllegalArgumentException(
                        "job " + id + " history moves illegally from " + from + " to " + to);
            }
        }
    }
}
