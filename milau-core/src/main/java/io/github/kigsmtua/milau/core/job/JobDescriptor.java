package io.github.kigsmtua.milau.core.job;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * What a job runs, in a form any language can read and write: the portable half of a {@link Job}.
 *
 * <p>The descriptor never changes after the job is created. Its JSON form is specified in
 * {@code docs/job-descriptor.md} and read and written by
 * {@link io.github.kigsmtua.milau.core.json.JobDescriptorJson}. Timestamps are kept to the
 * microsecond.
 *
 * @param id the job's UUIDv7 id
 * @param type the logical job type, which a handler registry maps to code; never a class name
 * @param queue the queue the job is claimed from
 * @param name a human-readable name for dashboards
 * @param args the handler's arguments as the text of a JSON object
 * @param labels labels for filtering, without duplicates
 * @param metadata string keys and values for integrations, sorted by key
 * @param maxRetries how many times a failed job may be retried
 * @param createdAt when the job was created
 */
public record JobDescriptor(
        JobId id,
        String type,
        String queue,
        String name,
        String args,
        List<String> labels,
        Map<String, String> metadata,
        int maxRetries,
        Instant createdAt) {

    /** The version of the JSON job descriptor schema this code reads and writes. */
    public static final int SCHEMA_VERSION = 1;

    /** Validates every field against {@link JobConstraints} and makes defensive copies. */
    public JobDescriptor {
        Objects.requireNonNull(id, "id");
        JobConstraints.requireType(type);
        JobConstraints.requireQueue(queue);
        JobConstraints.requireName(name);
        requireJsonObjectText(args);
        labels = JobConstraints.requireLabels(labels);
        metadata = JobConstraints.requireMetadata(metadata);
        JobConstraints.requireMaxRetries(maxRetries);
        createdAt = Times.normalize(createdAt, "createdAt");
    }

    /**
     * A shallow check that {@code args} looks like a JSON object. The JSON layer does the full check
     * when it parses a descriptor.
     */
    private static void requireJsonObjectText(String args) {
        Objects.requireNonNull(args, "args");
        String trimmed = args.strip();
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
            throw new IllegalArgumentException("args must be the text of a JSON object");
        }
    }
}
