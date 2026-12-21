package io.github.kigsmtua.milau.core.json;

import java.lang.reflect.Type;
import java.util.Objects;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper.Builder;

/**
 * The default {@link JsonMapper}, backed by Jackson 3.
 *
 * <p>The default configuration reads numbers exactly (fractions as {@code BigDecimal}, written back
 * in plain notation), rejects duplicate object members and trailing content, ignores unknown
 * properties so a newer producer's extra fields do not break an older consumer, and writes
 * {@code java.time} values as ISO-8601 strings.
 */
public final class JacksonJsonMapper implements JsonMapper {

    private final tools.jackson.databind.json.JsonMapper mapper;

    /** Creates a mapper with Milau's default configuration. */
    public JacksonJsonMapper() {
        this(defaults().build());
    }

    /**
     * Wraps a Jackson mapper you configured, for example one started from {@link #defaults()}.
     *
     * @param mapper the Jackson mapper to use
     */
    public JacksonJsonMapper(tools.jackson.databind.json.JsonMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    /**
     * Returns a Jackson builder with Milau's default configuration, to customize and pass to
     * {@link #JacksonJsonMapper(tools.jackson.databind.json.JsonMapper)}.
     *
     * @return a new builder
     */
    public static Builder defaults() {
        return tools.jackson.databind.json.JsonMapper.builder()
                .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN);
    }

    @Override
    public String toJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JacksonException e) {
            throw new JsonMapperException("cannot write " + describe(value) + " as JSON", e);
        }
    }

    @Override
    public <T> T fromJson(String json, Class<T> type) {
        Objects.requireNonNull(json, "json");
        Objects.requireNonNull(type, "type");
        try {
            return mapper.readValue(json, type);
        } catch (JacksonException e) {
            throw new JsonMapperException("cannot read JSON as " + type.getName(), e);
        }
    }

    @Override
    public Object fromJson(String json, Type type) {
        Objects.requireNonNull(json, "json");
        Objects.requireNonNull(type, "type");
        try {
            return mapper.readValue(json, mapper.constructType(type));
        } catch (JacksonException e) {
            throw new JsonMapperException("cannot read JSON as " + type.getTypeName(), e);
        }
    }

    private static String describe(Object value) {
        return value == null ? "null" : "a " + value.getClass().getName();
    }
}
