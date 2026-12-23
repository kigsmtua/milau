package io.github.kigsmtua.milau.dashboard;

import io.github.kigsmtua.milau.dashboard.api.DashboardApi;
import io.github.kigsmtua.milau.dashboard.api.JobUpdate;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Follows one job for one event stream: says what changed since the last time it was asked. */
final class JobFollower {

    private static final Logger LOG = LoggerFactory.getLogger(JobFollower.class);

    private final DashboardApi api;
    private final String jobId;
    private long lastSequence;
    private JobUpdate latest;

    /**
     * @param afterSequence the last log line the client has; the first update brings what follows it
     */
    JobFollower(DashboardApi api, String jobId, long afterSequence) {
        this.api = api;
        this.jobId = jobId;
        this.lastSequence = afterSequence;
    }

    /** The number of the last log line the client has once it got every update so far. */
    long lastSequence() {
        return lastSequence;
    }

    /** Reads the job, and returns it if it changed or logged since the last call; always the first time. */
    Optional<JobUpdate> poll() {
        JobUpdate update;
        try {
            update = api.jobUpdate(jobId, lastSequence).orElse(null);
        } catch (RuntimeException e) {
            // Storage is unreachable, which the overview's poller already warns about; try again later.
            LOG.debug("Milau dashboard could not read job {} for live updates", jobId, e);
            return Optional.empty();
        }
        if (update == null) {
            return Optional.empty();
        }
        boolean changed = latest == null || !update.lines().isEmpty() || update.version() != latest.version()
                || !Objects.equals(update.progress(), latest.progress());
        latest = update;
        if (!update.lines().isEmpty()) {
            lastSequence = update.lines().getLast().sequence();
        }
        return changed ? Optional.of(update) : Optional.empty();
    }
}
