package io.github.kigsmtua.milau.storage.redis;

import static io.github.kigsmtua.milau.storage.redis.Replies.string;

import io.github.kigsmtua.milau.core.json.JobRecordJson;
import io.github.kigsmtua.milau.core.recurring.MissedRunPolicy;
import io.github.kigsmtua.milau.core.recurring.RecurringJob;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import io.github.kigsmtua.milau.core.storage.JobStorageException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * How a {@link RecurringJob} is kept in its hash, {@code {name}:recurring-job:<id>}: the schedule's
 * text and {@code zone} (empty for an interval), the run template ({@code type}, {@code queue},
 * {@code name}, {@code args}, {@code labels} and {@code metadata} as JSON, {@code max_retries}),
 * {@code missed_run_policy}, {@code next_run_at}, {@code created_at} and {@code updated_at} (ISO-8601)
 * and {@code version}.
 *
 * <p>The scripts read a recurring job as its id followed by {@link #FIELDS}, the order
 * {@code RECURRING_FIELDS} in {@code common.lua} uses too.
 */
final class RecurringJobHash {

    /** The fields a recurring job is read from, after its id. */
    static final String[] FIELDS = {"schedule", "zone", "type", "queue", "name", "args", "labels", "metadata",
        "max_retries", "missed_run_policy", "next_run_at", "created_at", "updated_at", "version"};

    private final JobRecordJson json;

    RecurringJobHash(JobRecordJson json) {
        this.json = Objects.requireNonNull(json, "json");
    }

    /** Adds the values of the {@link #FIELDS}, in order. */
    void addFields(List<String> args, RecurringJob recurringJob) {
        RecurringJobDefinition definition = recurringJob.definition();
        ZoneId zone = definition.schedule().zone();
        args.add(definition.schedule().expression());
        args.add(zone == null ? "" : zone.getId());
        args.add(definition.type());
        args.add(definition.queue());
        args.add(definition.name());
        args.add(definition.args());
        args.add(json.writeStrings(definition.labels()));
        args.add(json.writeMetadata(definition.metadata()));
        args.add(Integer.toString(definition.maxRetries()));
        args.add(definition.missedRunPolicy().name());
        args.add(recurringJob.nextRunAt().toString());
        args.add(recurringJob.createdAt().toString());
        args.add(recurringJob.updatedAt().toString());
        args.add(Long.toString(recurringJob.version()));
    }

    /**
     * Rebuilds a recurring job from its id followed by the {@link #FIELDS}.
     *
     * @return the recurring job, or empty if there is none
     * @throws JobStorageException if the hash cannot be read
     */
    Optional<RecurringJob> read(List<?> row) {
        String id = string(row, 0);
        String expression = string(row, 1);
        if (expression == null) {
            return Optional.empty();
        }
        try {
            String zone = string(row, 2);
            var definition = new RecurringJobDefinition(
                    id,
                    Schedule.parse(expression, zone == null || zone.isEmpty() ? null : ZoneId.of(zone)),
                    string(row, 3),
                    string(row, 4),
                    string(row, 5),
                    string(row, 6),
                    json.readStrings(string(row, 7)),
                    json.readMetadata(string(row, 8)),
                    Integer.parseInt(string(row, 9)),
                    MissedRunPolicy.valueOf(string(row, 10)));
            return Optional.of(new RecurringJob(
                    definition,
                    Instant.parse(string(row, 11)),
                    Instant.parse(string(row, 12)),
                    Instant.parse(string(row, 13)),
                    Long.parseLong(string(row, 14))));
        } catch (RuntimeException e) {
            throw new JobStorageException("recurring job " + id + " is stored in a form this version of Milau "
                    + "cannot read", e);
        }
    }
}
