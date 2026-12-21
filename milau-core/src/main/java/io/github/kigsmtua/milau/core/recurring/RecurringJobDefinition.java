package io.github.kigsmtua.milau.core.recurring;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobConstraints;
import io.github.kigsmtua.milau.core.job.JobDescriptor;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * What a recurring job runs and when: a stable id, a {@link Schedule}, the template every run's
 * {@link JobDescriptor} is made from, and what to do about missed runs. Immutable.
 *
 * <p>Every run carries two extra metadata entries: {@value #RECURRING_JOB_ID_METADATA}, the
 * recurring job's id, and, for a scheduled run, {@value #SLOT_METADATA}, the slot it runs for as an
 * ISO-8601 instant. A handler reads them from its {@code JobContext}.
 *
 * @param id the stable id the recurring job is created, updated, triggered and deleted by
 * @param schedule when it runs
 * @param type the job type of every run
 * @param queue the queue every run goes to
 * @param name the name of every run
 * @param args the arguments of every run, as the text of a JSON object
 * @param labels the labels of every run
 * @param metadata the metadata of every run, besides the two entries Milau adds
 * @param maxRetries how many times a failed run may be retried
 * @param missedRunPolicy what to do about runs missed while no server was scheduling
 */
public record RecurringJobDefinition(
        String id,
        Schedule schedule,
        String type,
        String queue,
        String name,
        String args,
        List<String> labels,
        Map<String, String> metadata,
        int maxRetries,
        MissedRunPolicy missedRunPolicy) {

    /** The metadata key that names the recurring job a run belongs to. */
    public static final String RECURRING_JOB_ID_METADATA = "milau.recurring-job-id";

    /** The metadata key that holds the slot a scheduled run is for. */
    public static final String SLOT_METADATA = "milau.recurring-slot";

    /** How many metadata entries a definition may hold, leaving room for the two Milau adds. */
    public static final int MAX_METADATA_ENTRIES = JobConstraints.MAX_METADATA_ENTRIES - 2;

    /** Validates every field against {@link JobConstraints} and makes defensive copies. */
    public RecurringJobDefinition {
        JobConstraints.requireRecurringJobId(id);
        Objects.requireNonNull(schedule, "schedule");
        JobConstraints.requireType(type);
        JobConstraints.requireQueue(queue);
        JobConstraints.requireName(name);
        Objects.requireNonNull(args, "args");
        String trimmed = args.strip();
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
            throw new IllegalArgumentException("args must be the text of a JSON object");
        }
        labels = JobConstraints.requireLabels(labels);
        metadata = JobConstraints.requireMetadata(metadata);
        if (metadata.containsKey(RECURRING_JOB_ID_METADATA) || metadata.containsKey(SLOT_METADATA)) {
            throw new IllegalArgumentException("metadata keys " + RECURRING_JOB_ID_METADATA + " and "
                    + SLOT_METADATA + " are reserved for the runs Milau makes");
        }
        if (metadata.size() > MAX_METADATA_ENTRIES) {
            throw new IllegalArgumentException("a recurring job has at most " + MAX_METADATA_ENTRIES
                    + " metadata entries, got " + metadata.size());
        }
        JobConstraints.requireMaxRetries(maxRetries);
        Objects.requireNonNull(missedRunPolicy, "missedRunPolicy");
    }

    /**
     * Makes the run for one slot: a new SCHEDULED job due at {@code slot}, so a slot in the past makes
     * it claimable at once.
     *
     * @param slot the slot the run is for
     * @param clock stamps the run's id and creation time
     * @return an unsaved job at version 0
     */
    public Job newRun(Instant slot, Clock clock) {
        Objects.requireNonNull(slot, "slot");
        return Job.scheduled(descriptor(clock, slot), slot);
    }

    /**
     * Makes a run outside the schedule, as triggering the recurring job does: a new ENQUEUED job
     * with no slot.
     *
     * @param clock stamps the run's id and creation time
     * @return an unsaved job at version 0
     */
    public Job newTriggeredRun(Clock clock) {
        return Job.enqueued(descriptor(clock, null));
    }

    private JobDescriptor descriptor(Clock clock, Instant slot) {
        Objects.requireNonNull(clock, "clock");
        var runMetadata = new LinkedHashMap<>(metadata);
        runMetadata.put(RECURRING_JOB_ID_METADATA, id);
        if (slot != null) {
            runMetadata.put(SLOT_METADATA, slot.toString());
        }
        return new JobDescriptor(
                JobId.newId(clock), type, queue, name, args, labels, runMetadata, maxRetries, clock.instant());
    }
}
