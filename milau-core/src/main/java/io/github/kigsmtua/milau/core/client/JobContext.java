package io.github.kigsmtua.milau.core.client;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobId;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * What a {@link JobHandler} can know about the job it is running.
 *
 * @param jobId the job's id
 * @param type the job type
 * @param name the job's name
 * @param attempt the current attempt, counting from 1
 * @param maxRetries how many times a failed job may be retried
 * @param labels the job's labels
 * @param metadata the job's metadata
 */
public record JobContext(
        JobId jobId,
        String type,
        String name,
        int attempt,
        int maxRetries,
        List<String> labels,
        Map<String, String> metadata) {

    /** Requires every field and makes defensive copies. */
    public JobContext {
        Objects.requireNonNull(jobId, "jobId");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(name, "name");
        labels = List.copyOf(labels);
        metadata = Map.copyOf(metadata);
    }

    /**
     * Describes a job.
     *
     * @param job the job being run
     * @return its context
     */
    public static JobContext of(Job job) {
        return new JobContext(
                job.id(), job.type(), job.name(), job.attempt(), job.maxRetries(), job.labels(),
                job.metadata());
    }
}
