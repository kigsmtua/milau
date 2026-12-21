package io.github.kigsmtua.milau.core.json;

import io.github.kigsmtua.milau.core.job.JobConstraints;
import io.github.kigsmtua.milau.core.job.JobDescriptor;
import io.github.kigsmtua.milau.core.job.JobId;
import java.math.BigInteger;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Reads and writes the language-neutral JSON job descriptor, schema version
 * {@value JobDescriptor#SCHEMA_VERSION}, specified in {@code docs/job-descriptor.md}.
 *
 * <p>Writing emits every field in the documented order. Reading accepts any document that follows
 * the schema: it requires {@code schemaVersion}, {@code id}, {@code type}, {@code args} and
 * {@code createdAt}, fills the documented defaults for the optional fields, ignores unknown fields,
 * and refuses any other schema version. The JSON itself is parsed and printed by a
 * {@link JsonMapper}.
 */
public final class JobDescriptorJson {

    private final JsonMapper mapper;

    /**
     * Creates a codec that parses and prints with {@code mapper}.
     *
     * @param mapper the JSON mapper
     */
    public JobDescriptorJson(JsonMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    /**
     * Writes a descriptor as JSON.
     *
     * @param descriptor the descriptor
     * @return the JSON text
     * @throws IllegalArgumentException if the descriptor's args are not a JSON object
     * @throws JsonMapperException if the args are not valid JSON
     */
    public String write(JobDescriptor descriptor) {
        Objects.requireNonNull(descriptor, "descriptor");
        var fields = new LinkedHashMap<String, Object>();
        fields.put("schemaVersion", JobDescriptor.SCHEMA_VERSION);
        fields.put("id", descriptor.id().toString());
        fields.put("type", descriptor.type());
        fields.put("queue", descriptor.queue());
        fields.put("name", descriptor.name());
        fields.put("args", parseArgs(descriptor.args()));
        fields.put("labels", descriptor.labels());
        fields.put("metadata", descriptor.metadata());
        fields.put("maxRetries", descriptor.maxRetries());
        fields.put("createdAt", descriptor.createdAt().toString());
        return mapper.toJson(fields);
    }

    /**
     * Reads a descriptor from JSON.
     *
     * @param json the JSON text
     * @return the descriptor
     * @throws IllegalArgumentException if the document does not follow the schema, or uses another
     *     schema version
     * @throws JsonMapperException if the text is not valid JSON
     */
    public JobDescriptor read(String json) {
        Object root = mapper.fromJson(Objects.requireNonNull(json, "json"), Object.class);
        if (!(root instanceof Map<?, ?> fields)) {
            throw invalid("the document must be a JSON object");
        }
        int schemaVersion = integer(fields, "schemaVersion");
        if (schemaVersion != JobDescriptor.SCHEMA_VERSION) {
            throw invalid("schemaVersion " + schemaVersion + " is not supported; this version of Milau "
                    + "reads schemaVersion " + JobDescriptor.SCHEMA_VERSION);
        }
        String id = string(fields, "id");
        String type = string(fields, "type");
        String queue = fields.containsKey("queue") ? string(fields, "queue") : JobConstraints.DEFAULT_QUEUE;
        String name = fields.containsKey("name") ? string(fields, "name") : type;
        String args = mapper.toJson(object(fields, "args"));
        List<String> labels = fields.containsKey("labels") ? strings(fields, "labels") : List.of();
        Map<String, String> metadata =
                fields.containsKey("metadata") ? stringMap(fields, "metadata") : Map.of();
        int maxRetries = fields.containsKey("maxRetries")
                ? integer(fields, "maxRetries")
                : JobConstraints.DEFAULT_MAX_RETRIES;
        String createdAt = string(fields, "createdAt");
        Instant created;
        try {
            created = Instant.parse(createdAt);
        } catch (DateTimeParseException e) {
            throw invalid("createdAt must be an ISO-8601 UTC timestamp: " + createdAt);
        }
        try {
            return new JobDescriptor(
                    JobId.parse(id), type, queue, name, args, labels, metadata, maxRetries, created);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("invalid job descriptor: " + e.getMessage(), e);
        }
    }

    private Map<?, ?> parseArgs(String args) {
        if (!(mapper.fromJson(args, Object.class) instanceof Map<?, ?> object)) {
            throw new IllegalArgumentException("args must be a JSON object");
        }
        return object;
    }

    private static Object required(Map<?, ?> fields, String name) {
        Object value = fields.get(name);
        if (value == null) {
            throw invalid(name + " is required");
        }
        return value;
    }

    private static String string(Map<?, ?> fields, String name) {
        if (!(required(fields, name) instanceof String value)) {
            throw invalid(name + " must be a string");
        }
        return value;
    }

    private static int integer(Map<?, ?> fields, String name) {
        Object value = required(fields, name);
        BigInteger exact = switch (value) {
            case Integer i -> BigInteger.valueOf(i);
            case Long l -> BigInteger.valueOf(l);
            case Short s -> BigInteger.valueOf(s);
            case Byte b -> BigInteger.valueOf(b);
            case BigInteger big -> big;
            default -> throw invalid(name + " must be an integer");
        };
        try {
            return exact.intValueExact();
        } catch (ArithmeticException e) {
            throw invalid(name + " is out of range: " + exact);
        }
    }

    private static Map<?, ?> object(Map<?, ?> fields, String name) {
        if (!(required(fields, name) instanceof Map<?, ?> value)) {
            throw invalid(name + " must be a JSON object");
        }
        return value;
    }

    private static List<String> strings(Map<?, ?> fields, String name) {
        if (!(required(fields, name) instanceof List<?> values)) {
            throw invalid(name + " must be an array of strings");
        }
        var result = new ArrayList<String>(values.size());
        for (Object value : values) {
            if (!(value instanceof String text)) {
                throw invalid(name + " must be an array of strings");
            }
            result.add(text);
        }
        return result;
    }

    private static Map<String, String> stringMap(Map<?, ?> fields, String name) {
        var result = new LinkedHashMap<String, String>();
        for (Map.Entry<?, ?> entry : object(fields, name).entrySet()) {
            if (!(entry.getKey() instanceof String key) || !(entry.getValue() instanceof String value)) {
                throw invalid(name + " must map strings to strings");
            }
            result.put(key, value);
        }
        return result;
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException("invalid job descriptor: " + message);
    }
}
