package io.github.kigsmtua.milau.core.json;

/**
 * Turns Java values into JSON text and back. Milau uses it for job arguments and the job descriptor;
 * plug in another JSON library by implementing it.
 *
 * <p>Implementations must be thread-safe and must:
 *
 * <ul>
 *   <li>write a {@code record} or bean as a JSON object of its properties, and read it back;
 *   <li>read a document as {@code Object.class} into plain Java values: a JSON object as a
 *       {@code Map<String, Object>} that keeps member order, an array as a {@code List<Object>},
 *       a string as a {@code String}, {@code true}/{@code false} as a {@code Boolean}, {@code null}
 *       as {@code null}, and a number as a {@code Number} that holds its exact value (such as
 *       {@code BigDecimal} for a fraction), and write those values back as the same JSON;
 *   <li>throw {@link JsonMapperException} for anything it cannot write or read.
 * </ul>
 *
 * <p>{@link JacksonJsonMapper} is the default.
 */
public interface JsonMapper {

    /**
     * Writes a value as JSON.
     *
     * @param value the value
     * @return its JSON text
     * @throws JsonMapperException if the value cannot be written
     */
    String toJson(Object value);

    /**
     * Reads JSON text as a value of {@code type}.
     *
     * @param <T> the result type
     * @param json the JSON text
     * @param type the class to read into; {@code Object.class} reads plain Java values
     * @return the value
     * @throws JsonMapperException if the text is not valid JSON or does not fit {@code type}
     */
    <T> T fromJson(String json, Class<T> type);
}
