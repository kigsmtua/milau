package io.github.kigsmtua.milau.core.job;

import java.time.Instant;
import java.util.Objects;

/**
 * One entry in a job's state history: the state it moved to, when, and the facts of that move.
 *
 * <p>The type is sealed, so a {@code switch} over a state change is checked for exhaustiveness.
 * Every timestamp is kept to the microsecond.
 */
public sealed interface StateChange {

    /**
     * Returns when the job moved into this state.
     *
     * @return the time of the move
     */
    Instant at();

    /**
     * Returns the state the job moved to.
     *
     * @return the state
     */
    default JobState state() {
        return switch (this) {
            case Scheduled _ -> JobState.SCHEDULED;
            case Enqueued _ -> JobState.ENQUEUED;
            case Processing _ -> JobState.PROCESSING;
            case Succeeded _ -> JobState.SUCCEEDED;
            case Failed _ -> JobState.FAILED;
            case Deleted _ -> JobState.DELETED;
        };
    }

    /**
     * The job waits until {@code scheduledAt}.
     *
     * @param at when the job was scheduled
     * @param scheduledAt when the job becomes claimable
     * @param reason why, such as {@code created} or {@code retry}
     */
    record Scheduled(Instant at, Instant scheduledAt, String reason) implements StateChange {

        /** Normalizes the timestamps and requires a reason. */
        public Scheduled {
            at = Times.normalize(at, "at");
            scheduledAt = Times.normalize(scheduledAt, "scheduledAt");
            requireReason(reason);
        }
    }

    /**
     * The job is ready to be claimed.
     *
     * @param at when the job was enqueued
     * @param reason why, such as {@code created} or {@code lease expired}
     */
    record Enqueued(Instant at, String reason) implements StateChange {

        /** Normalizes the timestamp and requires a reason. */
        public Enqueued {
            at = Times.normalize(at, "at");
            requireReason(reason);
        }
    }

    /**
     * A worker claimed the job and started attempt number {@code attempt}.
     *
     * @param at when the job was claimed
     * @param owner the worker that claimed it
     * @param attempt the attempt that started, counting from 1
     */
    record Processing(Instant at, String owner, int attempt) implements StateChange {

        /** Normalizes the timestamp and checks the owner and attempt. */
        public Processing {
            at = Times.normalize(at, "at");
            JobConstraints.requireOwner(owner);
            if (attempt < 1) {
                throw new IllegalArgumentException("attempt counts from 1, got " + attempt);
            }
        }
    }

    /**
     * The job finished without error.
     *
     * @param at when the job finished
     */
    record Succeeded(Instant at) implements StateChange {

        /** Normalizes the timestamp. */
        public Succeeded {
            at = Times.normalize(at, "at");
        }
    }

    /**
     * The job failed and will not be retried automatically.
     *
     * @param at when the job failed
     * @param failure why it failed
     */
    record Failed(Instant at, JobFailure failure) implements StateChange {

        /** Normalizes the timestamp and requires a failure. */
        public Failed {
            at = Times.normalize(at, "at");
            Objects.requireNonNull(failure, "failure");
        }
    }

    /**
     * The job was deleted.
     *
     * @param at when the job was deleted
     * @param reason why
     */
    record Deleted(Instant at, String reason) implements StateChange {

        /** Normalizes the timestamp and requires a reason. */
        public Deleted {
            at = Times.normalize(at, "at");
            requireReason(reason);
        }
    }

    private static void requireReason(String reason) {
        Objects.requireNonNull(reason, "reason");
        if (reason.isBlank()) {
            throw new IllegalArgumentException("reason must not be blank");
        }
    }
}
