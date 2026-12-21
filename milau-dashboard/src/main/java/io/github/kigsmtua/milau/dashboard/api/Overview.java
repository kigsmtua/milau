package io.github.kigsmtua.milau.dashboard.api;

import java.util.Map;
import java.util.Objects;

/**
 * How many jobs are in each state, and how many servers and recurring jobs there are.
 *
 * @param at when the counts were read, as an ISO-8601 instant
 * @param jobs how many jobs each state holds, by state name in the order of
 *     {@link io.github.kigsmtua.milau.core.job.JobState}
 * @param servers how many background job servers are known
 * @param recurringJobs how many recurring jobs there are, or {@code null} when the storage keeps none
 */
public record Overview(String at, Map<String, Long> jobs, int servers, Long recurringJobs) {

    /** Requires the time and counts. */
    public Overview {
        Objects.requireNonNull(at, "at");
        Objects.requireNonNull(jobs, "jobs");
    }

    /**
     * Tells whether another overview has the same counts, whenever it was read.
     *
     * @param other the other overview
     * @return {@code true} if every count is the same
     */
    public boolean sameCountsAs(Overview other) {
        return other != null
                && jobs.equals(other.jobs)
                && servers == other.servers
                && Objects.equals(recurringJobs, other.recurringJobs);
    }
}
