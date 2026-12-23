package io.github.kigsmtua.milau.core.json;

import io.github.kigsmtua.milau.core.job.JobFailure;
import io.github.kigsmtua.milau.core.job.JobLogLevel;
import io.github.kigsmtua.milau.core.job.JobLogLine;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.job.StateChange;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The JSON that storage providers keep beside a job's other fields: its state history, its metadata,
 * lists of strings such as its labels and, where a store has no columns for them, its log lines. Every provider writes them the same way, so the stored
 * form is the same whichever store holds the job.
 *
 * <p>The history is an array of objects, oldest first. Each has {@code state} and {@code at} (an
 * ISO-8601 UTC timestamp) and the facts of its state:
 *
 * <pre>
 * SCHEDULED   scheduledAt, reason
 * ENQUEUED    reason
 * PROCESSING  owner, attempt
 * SUCCEEDED   (nothing more)
 * FAILED      failure: {type, message, details}
 * DELETED     reason
 * </pre>
 *
 * <p>Metadata is an object mapping strings to strings, and a list of strings is an array of strings.
 * A log line is an object with {@code attempt}, {@code at}, {@code level} and {@code message}.
 * Every read method throws {@link IllegalArgumentException} for JSON of the wrong shape.
 */
public final class JobRecordJson {

    private final JsonMapper mapper;

    /**
     * Creates a codec on a JSON mapper.
     *
     * @param mapper the mapper that writes and parses the JSON
     */
    public JobRecordJson(JsonMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    /**
     * Writes a state history.
     *
     * @param history the state changes, oldest first
     * @return a JSON array
     */
    public String writeHistory(List<StateChange> history) {
        var entries = new ArrayList<Map<String, Object>>(history.size());
        for (StateChange change : history) {
            var entry = new LinkedHashMap<String, Object>();
            entry.put("state", change.state().name());
            entry.put("at", change.at().toString());
            switch (change) {
                case StateChange.Scheduled scheduled -> {
                    entry.put("scheduledAt", scheduled.scheduledAt().toString());
                    entry.put("reason", scheduled.reason());
                }
                case StateChange.Enqueued enqueued -> entry.put("reason", enqueued.reason());
                case StateChange.Processing processing -> {
                    entry.put("owner", processing.owner());
                    entry.put("attempt", processing.attempt());
                }
                case StateChange.Succeeded _ -> {
                    // Nothing beyond the time.
                }
                case StateChange.Failed failed -> {
                    var failure = new LinkedHashMap<String, Object>();
                    failure.put("type", failed.failure().type());
                    failure.put("message", failed.failure().message());
                    failure.put("details", failed.failure().details());
                    entry.put("failure", failure);
                }
                case StateChange.Deleted deleted -> entry.put("reason", deleted.reason());
            }
            entries.add(entry);
        }
        return mapper.toJson(entries);
    }

    /**
     * Reads a state history written by {@link #writeHistory}.
     *
     * @param json a JSON array
     * @return the state changes, oldest first
     * @throws IllegalArgumentException if the JSON is not a history
     */
    public List<StateChange> readHistory(String json) {
        if (!(mapper.fromJson(json, Object.class) instanceof List<?> entries)) {
            throw new IllegalArgumentException("history must be a JSON array");
        }
        var history = new ArrayList<StateChange>(entries.size());
        for (Object item : entries) {
            if (!(item instanceof Map<?, ?> entry)) {
                throw new IllegalArgumentException("each history entry must be a JSON object");
            }
            Instant at = instant(entry, "at");
            history.add(switch (JobState.valueOf(string(entry, "state"))) {
                case SCHEDULED -> new StateChange.Scheduled(
                        at, instant(entry, "scheduledAt"), string(entry, "reason"));
                case ENQUEUED -> new StateChange.Enqueued(at, string(entry, "reason"));
                case PROCESSING -> new StateChange.Processing(
                        at, string(entry, "owner"), integer(entry, "attempt"));
                case SUCCEEDED -> new StateChange.Succeeded(at);
                case FAILED -> new StateChange.Failed(at, failure(entry));
                case DELETED -> new StateChange.Deleted(at, string(entry, "reason"));
            });
        }
        return history;
    }

    /**
     * Writes metadata.
     *
     * @param metadata the metadata
     * @return a JSON object
     */
    public String writeMetadata(Map<String, String> metadata) {
        return mapper.toJson(metadata);
    }

    /**
     * Reads metadata written by {@link #writeMetadata}.
     *
     * @param json a JSON object of strings
     * @return the metadata, in the order of the JSON
     * @throws IllegalArgumentException if the JSON is not an object of strings
     */
    public Map<String, String> readMetadata(String json) {
        if (!(mapper.fromJson(json, Object.class) instanceof Map<?, ?> object)) {
            throw new IllegalArgumentException("metadata must be a JSON object");
        }
        var metadata = new LinkedHashMap<String, String>();
        for (Map.Entry<?, ?> entry : object.entrySet()) {
            if (!(entry.getKey() instanceof String key) || !(entry.getValue() instanceof String value)) {
                throw new IllegalArgumentException("metadata must map strings to strings");
            }
            metadata.put(key, value);
        }
        return metadata;
    }

    /**
     * Writes a list of strings, such as a job's labels.
     *
     * @param strings the strings
     * @return a JSON array
     */
    public String writeStrings(List<String> strings) {
        return mapper.toJson(strings);
    }

    /**
     * Reads a list of strings written by {@link #writeStrings}.
     *
     * @param json a JSON array of strings
     * @return the strings, in order
     * @throws IllegalArgumentException if the JSON is not an array of strings
     */
    public List<String> readStrings(String json) {
        if (!(mapper.fromJson(json, Object.class) instanceof List<?> items)) {
            throw new IllegalArgumentException("a list of strings must be a JSON array");
        }
        var strings = new ArrayList<String>(items.size());
        for (Object item : items) {
            if (!(item instanceof String text)) {
                throw new IllegalArgumentException("a list of strings must hold only strings");
            }
            strings.add(text);
        }
        return strings;
    }

    /**
     * Writes a log line, without its sequence, which the store keeps by the line's position.
     *
     * @param line the line
     * @return a JSON object
     */
    public String writeLogLine(JobLogLine line) {
        var object = new LinkedHashMap<String, Object>();
        object.put("attempt", line.attempt());
        object.put("at", line.at().toString());
        object.put("level", line.level().name());
        object.put("message", line.message());
        return mapper.toJson(object);
    }

    /**
     * Reads a log line written by {@link #writeLogLine}.
     *
     * @param sequence the line's number in the job's log
     * @param json a JSON object
     * @return the line
     * @throws IllegalArgumentException if the JSON is not a log line
     */
    public JobLogLine readLogLine(long sequence, String json) {
        if (!(mapper.fromJson(json, Object.class) instanceof Map<?, ?> object)) {
            throw new IllegalArgumentException("a log line must be a JSON object");
        }
        return new JobLogLine(sequence, integer(object, "attempt"), instant(object, "at"),
                JobLogLevel.valueOf(string(object, "level")), string(object, "message"));
    }

    private static JobFailure failure(Map<?, ?> entry) {
        if (!(entry.get("failure") instanceof Map<?, ?> failure)) {
            throw new IllegalArgumentException("a FAILED history entry needs a failure object");
        }
        return new JobFailure(string(failure, "type"), string(failure, "message"), string(failure, "details"));
    }

    private static String string(Map<?, ?> object, String name) {
        if (!(object.get(name) instanceof String value)) {
            throw new IllegalArgumentException("field " + name + " must be a string");
        }
        return value;
    }

    private static Instant instant(Map<?, ?> object, String name) {
        return Instant.parse(string(object, name));
    }

    private static int integer(Map<?, ?> object, String name) {
        if (!(object.get(name) instanceof Number value)) {
            throw new IllegalArgumentException("field " + name + " must be a number");
        }
        return Math.toIntExact(value.longValue());
    }
}
