package io.github.kigsmtua.milau.core.json;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JacksonJsonMapperTest {

    static final class Unwritable {
        public String getValue() {
            throw new IllegalStateException("cannot read value");
        }
    }

    record Invoice(long id, String customer, BigDecimal amount, Instant dueAt, List<String> lines) {}

    private final JsonMapper mapper = new JacksonJsonMapper();

    @Test
    void writesAndReadsARecord() {
        var invoice = new Invoice(7, "acme", new BigDecimal("12.50"), Instant.parse("2027-01-01T00:00:00Z"),
                List.of("a", "b"));

        String json = mapper.toJson(invoice);

        assertThat(json).isEqualTo("{\"id\":7,\"customer\":\"acme\",\"amount\":12.50,"
                + "\"dueAt\":\"2027-01-01T00:00:00Z\",\"lines\":[\"a\",\"b\"]}");
        assertThat(mapper.fromJson(json, Invoice.class)).isEqualTo(invoice);
    }

    @Test
    void readsPlainValuesWithExactNumbers() {
        Object value = mapper.fromJson(
                "{\"b\":0.1,\"a\":12345678901234567890,\"c\":[true,null,\"x\"],\"d\":1e2}", Object.class);

        assertThat(value).isInstanceOf(Map.class);
        Map<?, ?> object = (Map<?, ?>) value;
        assertThat(new java.util.ArrayList<Object>(object.keySet())).containsExactly("b", "a", "c", "d");
        assertThat(object.get("b")).isEqualTo(new BigDecimal("0.1"));
        assertThat(object.get("a")).hasToString("12345678901234567890");
        assertThat(object.get("c")).isEqualTo(java.util.Arrays.asList(true, null, "x"));
        assertThat(mapper.toJson(object)).isEqualTo(
                "{\"b\":0.1,\"a\":12345678901234567890,\"c\":[true,null,\"x\"],\"d\":100}");
    }

    @Test
    void ignoresUnknownProperties() {
        Invoice invoice = mapper.fromJson("{\"id\":1,\"customer\":\"c\",\"amount\":1,\"dueAt\":null,"
                + "\"lines\":[],\"addedLater\":true}", Invoice.class);

        assertThat(invoice.id()).isEqualTo(1);
    }

    @Test
    void wrapsErrorsInJsonMapperException() {
        assertThatThrownBy(() -> mapper.fromJson("{not json", Object.class)).isInstanceOf(JsonMapperException.class);
        assertThatThrownBy(() -> mapper.fromJson("{\"a\":1,\"a\":2}", Object.class))
                .isInstanceOf(JsonMapperException.class);
        assertThatThrownBy(() -> mapper.fromJson("{} {}", Object.class)).isInstanceOf(JsonMapperException.class);
        assertThatThrownBy(() -> mapper.fromJson("{\"id\":\"x\"}", Invoice.class))
                .isInstanceOf(JsonMapperException.class);
        assertThatThrownBy(() -> mapper.toJson(new Unwritable())).isInstanceOf(JsonMapperException.class);
    }
}
