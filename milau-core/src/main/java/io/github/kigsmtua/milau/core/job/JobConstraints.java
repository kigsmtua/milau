package io.github.kigsmtua.milau.core.job;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * The limits and defaults every job obeys. They are part of the language-neutral job format
 * ({@code docs/job-descriptor.md}), so every SDK and storage provider can rely on them. Lengths count
 * Unicode code points, so they mean the same in every language.
 */
public final class JobConstraints {

    /** The queue a job goes to when none is given. */
    public static final String DEFAULT_QUEUE = "default";

    /** How many times a failed job is retried when no limit is given. */
    public static final int DEFAULT_MAX_RETRIES = 10;

    /** The highest allowed {@code maxRetries}. */
    public static final int MAX_RETRIES_LIMIT = 100;

    /** The longest allowed job type. */
    public static final int MAX_TYPE_LENGTH = 128;

    /** The longest allowed queue name. */
    public static final int MAX_QUEUE_LENGTH = 64;

    /** The longest allowed job name. */
    public static final int MAX_NAME_LENGTH = 256;

    /** The most labels a job can carry. */
    public static final int MAX_LABELS = 16;

    /** The longest allowed label. */
    public static final int MAX_LABEL_LENGTH = 64;

    /** The most metadata entries a job can carry. */
    public static final int MAX_METADATA_ENTRIES = 64;

    /** The longest allowed metadata key. */
    public static final int MAX_METADATA_KEY_LENGTH = 128;

    /** The longest allowed metadata value. */
    public static final int MAX_METADATA_VALUE_LENGTH = 4096;

    /** The longest allowed lease owner. */
    public static final int MAX_OWNER_LENGTH = 128;

    /** The most log lines kept per job; when a job writes more, the oldest are dropped. */
    public static final int MAX_LOG_LINES = 1000;

    /** The longest log message kept; a longer one is cut. */
    public static final int MAX_LOG_MESSAGE_LENGTH = 2000;

    /** The longest allowed recurring job id. */
    public static final int MAX_RECURRING_JOB_ID_LENGTH = 128;

    /**
     * Job types and queue names: an ASCII letter or digit, then letters, digits, {@code .},
     * {@code _}, {@code :} or {@code -}.
     */
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]*");

    private JobConstraints() {
    }

    /**
     * Checks a job type.
     *
     * @param type the logical job type, such as {@code email.send-welcome}
     * @return {@code type}
     * @throws IllegalArgumentException if it is not a valid identifier of at most
     *     {@value #MAX_TYPE_LENGTH} characters
     */
    public static String requireType(String type) {
        return requireIdentifier(type, "type", MAX_TYPE_LENGTH);
    }

    /**
     * Checks a queue name.
     *
     * @param queue the queue name
     * @return {@code queue}
     * @throws IllegalArgumentException if it is not a valid identifier of at most
     *     {@value #MAX_QUEUE_LENGTH} characters
     */
    public static String requireQueue(String queue) {
        return requireIdentifier(queue, "queue", MAX_QUEUE_LENGTH);
    }

    /**
     * Checks a job name: free text for people, shown by dashboards.
     *
     * @param name the name
     * @return {@code name}
     * @throws IllegalArgumentException if it is blank, longer than {@value #MAX_NAME_LENGTH}
     *     characters or holds control characters
     */
    public static String requireName(String name) {
        return requireText(name, "name", MAX_NAME_LENGTH);
    }

    /**
     * Checks labels and returns them without duplicates, in first-seen order.
     *
     * @param labels the labels
     * @return an unmodifiable copy without duplicates
     * @throws IllegalArgumentException if a label is invalid or there are more than
     *     {@value #MAX_LABELS}
     */
    public static List<String> requireLabels(Collection<String> labels) {
        Objects.requireNonNull(labels, "labels");
        var unique = new LinkedHashSet<String>();
        for (String label : labels) {
            unique.add(requireText(label, "label", MAX_LABEL_LENGTH));
        }
        if (unique.size() > MAX_LABELS) {
            throw new IllegalArgumentException(
                    "a job has at most " + MAX_LABELS + " labels, got " + unique.size());
        }
        return List.copyOf(unique);
    }

    /**
     * Checks metadata and returns it sorted by key.
     *
     * @param metadata string keys and values for integrations, such as trace context
     * @return an unmodifiable copy sorted by key
     * @throws IllegalArgumentException if an entry is invalid or there are more than
     *     {@value #MAX_METADATA_ENTRIES}
     */
    public static Map<String, String> requireMetadata(Map<String, String> metadata) {
        Objects.requireNonNull(metadata, "metadata");
        if (metadata.size() > MAX_METADATA_ENTRIES) {
            throw new IllegalArgumentException("a job has at most " + MAX_METADATA_ENTRIES
                    + " metadata entries, got " + metadata.size());
        }
        var sorted = new TreeMap<String, String>();
        metadata.forEach((key, value) -> {
            requireText(key, "metadata key", MAX_METADATA_KEY_LENGTH);
            Objects.requireNonNull(value, () -> "metadata value for " + key);
            if (codePoints(value) > MAX_METADATA_VALUE_LENGTH) {
                throw new IllegalArgumentException("metadata value for " + key + " is longer than "
                        + MAX_METADATA_VALUE_LENGTH + " characters");
            }
            sorted.put(key, value);
        });
        return Collections.unmodifiableMap(sorted);
    }

    /**
     * Checks a retry limit.
     *
     * @param maxRetries how many times a failed job may be retried
     * @return {@code maxRetries}
     * @throws IllegalArgumentException if it is negative or above {@value #MAX_RETRIES_LIMIT}
     */
    public static int requireMaxRetries(int maxRetries) {
        if (maxRetries < 0 || maxRetries > MAX_RETRIES_LIMIT) {
            throw new IllegalArgumentException(
                    "maxRetries must be between 0 and " + MAX_RETRIES_LIMIT + ", got " + maxRetries);
        }
        return maxRetries;
    }

    /**
     * Checks the owner of a lease: the worker that holds it.
     *
     * @param owner the owner
     * @return {@code owner}
     * @throws IllegalArgumentException if it is blank, longer than {@value #MAX_OWNER_LENGTH}
     *     characters or holds control characters
     */
    public static String requireOwner(String owner) {
        return requireText(owner, "owner", MAX_OWNER_LENGTH);
    }

    /**
     * Checks a recurring job id: the stable name a recurring job is created, updated, triggered and
     * deleted by.
     *
     * @param id the id, such as {@code reports.daily}
     * @return {@code id}
     * @throws IllegalArgumentException if it is not a valid identifier of at most
     *     {@value #MAX_RECURRING_JOB_ID_LENGTH} characters
     */
    public static String requireRecurringJobId(String id) {
        return requireIdentifier(id, "recurring job id", MAX_RECURRING_JOB_ID_LENGTH);
    }

    private static String requireIdentifier(String value, String what, int maxLength) {
        Objects.requireNonNull(value, what);
        if (value.length() > maxLength || !IDENTIFIER.matcher(value).matches()) {
            throw new IllegalArgumentException(what + " must be 1-" + maxLength
                    + " characters of [A-Za-z0-9._:-], starting with a letter or digit: '" + value + "'");
        }
        return value;
    }

    private static int codePoints(String value) {
        return value.codePointCount(0, value.length());
    }

    private static String requireText(String value, String what, int maxLength) {
        Objects.requireNonNull(value, what);
        if (value.isBlank()) {
            throw new IllegalArgumentException(what + " must not be blank");
        }
        if (codePoints(value) > maxLength) {
            throw new IllegalArgumentException(
                    what + " is longer than " + maxLength + " characters: '" + value + "'");
        }
        if (value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(what + " must not contain control characters");
        }
        return value;
    }
}
