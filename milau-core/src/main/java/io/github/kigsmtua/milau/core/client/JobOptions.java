package io.github.kigsmtua.milau.core.client;

import io.github.kigsmtua.milau.core.job.JobConstraints;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * How a job is created: its queue, name, labels, metadata and retry limit. Immutable; each
 * {@code with} method returns a changed copy.
 *
 * <pre>{@code
 * JobOptions options = JobOptions.defaults()
 *         .withQueue("emails")
 *         .withName("Welcome user 42")
 *         .withLabels("onboarding")
 *         .withMaxRetries(3);
 * }</pre>
 *
 * @param queue the queue to put the job on
 * @param name the job's name, or {@code null} to use the job type
 * @param labels labels for filtering
 * @param metadata string keys and values for integrations
 * @param maxRetries how many times a failed job may be retried
 */
public record JobOptions(
        String queue, String name, List<String> labels, Map<String, String> metadata, int maxRetries) {

    private static final JobOptions DEFAULTS = new JobOptions(
            JobConstraints.DEFAULT_QUEUE, null, List.of(), Map.of(), JobConstraints.DEFAULT_MAX_RETRIES);

    /** Validates every field against {@link JobConstraints}. */
    public JobOptions {
        JobConstraints.requireQueue(queue);
        if (name != null) {
            JobConstraints.requireName(name);
        }
        labels = JobConstraints.requireLabels(labels);
        metadata = JobConstraints.requireMetadata(metadata);
        JobConstraints.requireMaxRetries(maxRetries);
    }

    /**
     * Returns the defaults: the {@code default} queue, the job type as name, no labels, no metadata
     * and {@value JobConstraints#DEFAULT_MAX_RETRIES} retries.
     *
     * @return the default options
     */
    public static JobOptions defaults() {
        return DEFAULTS;
    }

    /**
     * Returns a copy on another queue.
     *
     * @param newQueue the queue
     * @return the changed options
     */
    public JobOptions withQueue(String newQueue) {
        return new JobOptions(newQueue, name, labels, metadata, maxRetries);
    }

    /**
     * Returns a copy with another name.
     *
     * @param newName the name
     * @return the changed options
     */
    public JobOptions withName(String newName) {
        return new JobOptions(queue, Objects.requireNonNull(newName, "name"), labels, metadata, maxRetries);
    }

    /**
     * Returns a copy with these labels in place of the current ones.
     *
     * @param newLabels the labels
     * @return the changed options
     */
    public JobOptions withLabels(String... newLabels) {
        return withLabels(Arrays.asList(newLabels));
    }

    /**
     * Returns a copy with these labels in place of the current ones.
     *
     * @param newLabels the labels
     * @return the changed options
     */
    public JobOptions withLabels(Collection<String> newLabels) {
        return new JobOptions(queue, name, List.copyOf(newLabels), metadata, maxRetries);
    }

    /**
     * Returns a copy with one more metadata entry, replacing any entry with the same key.
     *
     * @param key the key
     * @param value the value
     * @return the changed options
     */
    public JobOptions withMetadata(String key, String value) {
        var newMetadata = new LinkedHashMap<>(metadata);
        newMetadata.put(Objects.requireNonNull(key, "key"), Objects.requireNonNull(value, "value"));
        return new JobOptions(queue, name, labels, newMetadata, maxRetries);
    }

    /**
     * Returns a copy with this metadata in place of the current metadata.
     *
     * @param newMetadata the metadata
     * @return the changed options
     */
    public JobOptions withMetadata(Map<String, String> newMetadata) {
        return new JobOptions(queue, name, labels, newMetadata, maxRetries);
    }

    /**
     * Returns a copy with another retry limit.
     *
     * @param newMaxRetries how many times a failed job may be retried
     * @return the changed options
     */
    public JobOptions withMaxRetries(int newMaxRetries) {
        return new JobOptions(queue, name, labels, metadata, newMaxRetries);
    }
}
