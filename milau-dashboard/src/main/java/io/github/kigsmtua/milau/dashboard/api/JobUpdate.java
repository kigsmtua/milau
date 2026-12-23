package io.github.kigsmtua.milau.dashboard.api;

import java.util.List;

/**
 * What changes about a job while it runs: the data of the event stream's {@code job} events.
 *
 * @param id the job's id
 * @param state the state it is in
 * @param version its storage version, which goes up with every state change and lease renewal
 * @param progress how far its latest run has got, or {@code null} if it reported nothing or the job waits to
 *     run
 * @param lines the log lines written since the previous update, oldest first
 */
public record JobUpdate(String id, String state, long version, ProgressView progress, List<LogLineView> lines) {
}
