package io.github.kigsmtua.milau.dashboard.api;

import java.util.List;

/**
 * A recurring job.
 *
 * @param id its stable id
 * @param name the name of every run
 * @param type the job type of every run
 * @param queue the queue every run goes to
 * @param scheduleKind {@code cron} or {@code interval}
 * @param schedule the cron expression, or the interval as an ISO-8601 duration
 * @param zone the time zone a cron expression is read in, or {@code null} for an interval
 * @param nextRunAt the next slot without a run, as an ISO-8601 instant
 * @param missedRunPolicy what happens to runs missed while no server was scheduling
 * @param labels the labels of every run
 * @param maxRetries how many times a failed run may be retried
 * @param args the arguments of every run, as JSON
 * @param createdAt when it was first stored, as an ISO-8601 instant
 * @param updatedAt when its definition last changed, as an ISO-8601 instant
 */
public record RecurringJobView(
        String id,
        String name,
        String type,
        String queue,
        String scheduleKind,
        String schedule,
        String zone,
        String nextRunAt,
        String missedRunPolicy,
        List<String> labels,
        int maxRetries,
        Object args,
        String createdAt,
        String updatedAt) {
}
