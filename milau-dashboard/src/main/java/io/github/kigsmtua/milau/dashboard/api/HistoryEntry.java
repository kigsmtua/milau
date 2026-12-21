package io.github.kigsmtua.milau.dashboard.api;

import io.github.kigsmtua.milau.core.job.StateChange;

/**
 * One state a job has been in. Fields a state does not have are {@code null}.
 *
 * @param state the state's name
 * @param at when the job moved into it, as an ISO-8601 instant
 * @param reason why, for SCHEDULED, ENQUEUED and DELETED
 * @param scheduledAt when a SCHEDULED job becomes claimable
 * @param owner the worker that claimed a PROCESSING job
 * @param attempt the attempt a PROCESSING job started, counting from 1
 * @param failure why a FAILED job failed
 */
public record HistoryEntry(
        String state, String at, String reason, String scheduledAt, String owner, Integer attempt,
        FailureView failure) {

    static HistoryEntry of(StateChange change) {
        String state = change.state().name();
        String at = change.at().toString();
        return switch (change) {
            case StateChange.Scheduled s ->
                    new HistoryEntry(state, at, s.reason(), s.scheduledAt().toString(), null, null, null);
            case StateChange.Enqueued e -> new HistoryEntry(state, at, e.reason(), null, null, null, null);
            case StateChange.Processing p -> new HistoryEntry(state, at, null, null, p.owner(), p.attempt(), null);
            case StateChange.Succeeded _ -> new HistoryEntry(state, at, null, null, null, null, null);
            case StateChange.Failed f -> new HistoryEntry(state, at, null, null, null, null, FailureView.of(f.failure()));
            case StateChange.Deleted d -> new HistoryEntry(state, at, d.reason(), null, null, null, null);
        };
    }
}
