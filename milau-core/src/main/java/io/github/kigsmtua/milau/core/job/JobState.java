package io.github.kigsmtua.milau.core.job;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * The states a job moves through, and which moves are allowed.
 *
 * <p>The full table, with the reason for each move, is in {@code docs/job-states.md}:
 *
 * <pre>
 * from \ to    SCHEDULED ENQUEUED PROCESSING SUCCEEDED FAILED DELETED
 * SCHEDULED        x         x                                   x
 * ENQUEUED         x                   x                         x
 * PROCESSING       x         x                    x        x     x
 * SUCCEEDED        x         x                                   x
 * FAILED           x         x                                   x
 * DELETED          x         x
 * </pre>
 *
 * <p>A job is created {@link #SCHEDULED} or {@link #ENQUEUED} and only a claim moves it to
 * {@link #PROCESSING}. {@link #SCHEDULED} to {@link #SCHEDULED} moves the due time; no other state
 * moves to itself.
 */
public enum JobState {

    /** Waiting for its due time; claimable once that time has come. */
    SCHEDULED,

    /** Ready to be claimed now. */
    ENQUEUED,

    /** Claimed by a worker that holds a {@link Lease} on it. */
    PROCESSING,

    /** Finished without error. */
    SUCCEEDED,

    /** Failed and will not be retried automatically. */
    FAILED,

    /** Deleted: kept for inspection, never claimed, and restorable. */
    DELETED;

    private static final Map<JobState, Set<JobState>> ALLOWED = allowedTransitionTable();

    /**
     * Returns the states this state may move to.
     *
     * @return an unmodifiable set
     */
    public Set<JobState> allowedTransitions() {
        return ALLOWED.get(this);
    }

    /**
     * Tells whether a job in this state may move to {@code target}.
     *
     * @param target the state to move to
     * @return {@code true} if the move is in the transition table
     */
    public boolean canTransitionTo(JobState target) {
        return ALLOWED.get(this).contains(target);
    }

    /**
     * Tells whether a new job may start in this state.
     *
     * @return {@code true} for {@link #SCHEDULED} and {@link #ENQUEUED}
     */
    public boolean isInitial() {
        return this == SCHEDULED || this == ENQUEUED;
    }

    private static Map<JobState, Set<JobState>> allowedTransitionTable() {
        var table = new EnumMap<JobState, Set<JobState>>(JobState.class);
        for (JobState from : values()) {
            EnumSet<JobState> targets = switch (from) {
                case SCHEDULED -> EnumSet.of(SCHEDULED, ENQUEUED, DELETED);
                case ENQUEUED -> EnumSet.of(SCHEDULED, PROCESSING, DELETED);
                case PROCESSING -> EnumSet.of(SCHEDULED, ENQUEUED, SUCCEEDED, FAILED, DELETED);
                case SUCCEEDED, FAILED -> EnumSet.of(SCHEDULED, ENQUEUED, DELETED);
                case DELETED -> EnumSet.of(SCHEDULED, ENQUEUED);
            };
            table.put(from, Collections.unmodifiableSet(targets));
        }
        return Collections.unmodifiableMap(table);
    }
}
