package io.github.kigsmtua.milau.core.json;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.job.JobDescriptor;
import io.github.kigsmtua.milau.core.job.JobId;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JobDescriptorJsonTest {

    private final JsonMapper mapper = new JacksonJsonMapper();
    private final JobDescriptorJson codec = new JobDescriptorJson(mapper);

    private static String documentedExample() throws IOException {
        try (InputStream in = JobDescriptorJsonTest.class.getResourceAsStream("/job-descriptor-v1.example.json")) {
            assertThat(in).as("docs/schemas/job-descriptor-v1.example.json on the test classpath").isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void readsTheDocumentedExample() throws IOException {
        JobDescriptor descriptor = codec.read(documentedExample());

        assertThat(descriptor.id()).isEqualTo(JobId.parse("01a29819-624b-7c3a-8f2e-4d1c9a7b6e50"));
        assertThat(descriptor.id().timestamp()).isEqualTo(Instant.parse("2026-12-21T10:15:30.123Z"));
        assertThat(descriptor.type()).isEqualTo("email.send-welcome");
        assertThat(descriptor.queue()).isEqualTo("emails");
        assertThat(descriptor.name()).isEqualTo("Send welcome email to user 42");
        assertThat(descriptor.args()).isEqualTo("{\"userId\":42,\"locale\":\"en-GB\",\"discount\":0.15}");
        assertThat(descriptor.labels()).containsExactly("onboarding", "tenant:acme");
        assertThat(descriptor.metadata())
                .containsExactly(Map.entry("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"));
        assertThat(descriptor.maxRetries()).isEqualTo(5);
        assertThat(descriptor.createdAt()).isEqualTo(Instant.parse("2026-12-21T10:15:30.123456Z"));
    }

    @Test
    void writesTheDocumentedExampleBack() throws IOException {
        String example = documentedExample();

        String written = codec.write(codec.read(example));

        assertThat(mapper.fromJson(written, Object.class)).isEqualTo(mapper.fromJson(example, Object.class));
    }

    @Test
    void writesEveryFieldInTheDocumentedOrder() {
        JobDescriptor descriptor = new JobDescriptor(JobId.newId(), "t", "q", "n", "{}", List.of(), Map.of(), 0,
                Instant.parse("2026-12-21T10:15:30Z"));

        Map<?, ?> written = mapper.fromJson(codec.write(descriptor), Map.class);

        assertThat(written.keySet().stream().map(Object::toString)).containsExactly(
                "schemaVersion", "id", "type", "queue", "name", "args", "labels", "metadata", "maxRetries",
                "createdAt");
        assertThat(written.get("schemaVersion")).isEqualTo(1);
        assertThat(written.get("createdAt")).isEqualTo("2026-12-21T10:15:30Z");
    }

    @Test
    void roundTripsKeepEveryField() {
        JobDescriptor descriptor = new JobDescriptor(JobId.newId(), "billing.invoice", "billing", "Invoice 7",
                "{\"amount\":12.50,\"big\":123456789012345678901234567890,\"nested\":{\"list\":[1,\"two\",null]}}",
                List.of("b", "a"), Map.of("z", "1", "a", "2"), 7, Instant.parse("2026-12-21T10:15:30.000001Z"));

        assertThat(codec.read(codec.write(descriptor))).isEqualTo(descriptor);
    }

    @Test
    void fillsDefaultsForOptionalFields() {
        JobDescriptor descriptor = codec.read("""
                {"schemaVersion": 1, "id": "01a29819-624b-7c3a-8f2e-4d1c9a7b6e50", "type": "t",
                 "args": {}, "createdAt": "2026-12-21T10:15:30Z"}
                """);

        assertThat(descriptor.queue()).isEqualTo("default");
        assertThat(descriptor.name()).isEqualTo("t");
        assertThat(descriptor.labels()).isEmpty();
        assertThat(descriptor.metadata()).isEmpty();
        assertThat(descriptor.maxRetries()).isEqualTo(10);
    }

    @Test
    void ignoresUnknownFields() {
        JobDescriptor descriptor = codec.read(document(Map.of("futureField", Map.of("x", 1))));

        assertThat(descriptor.type()).isEqualTo("t");
    }

    @Test
    void refusesOtherSchemaVersions() {
        assertThatThrownBy(() -> codec.read(document(Map.of("schemaVersion", 2))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("schemaVersion 2 is not supported");
        assertThatThrownBy(() -> codec.read(document(Map.of("schemaVersion", "1"))))
                .hasMessageContaining("schemaVersion must be an integer");
    }

    @Test
    void refusesDocumentsThatBreakTheSchema() {
        assertThatThrownBy(() -> codec.read("[]")).hasMessageContaining("must be a JSON object");
        assertThatThrownBy(() -> codec.read(without("id"))).hasMessageContaining("id is required");
        assertThatThrownBy(() -> codec.read(without("type"))).hasMessageContaining("type is required");
        assertThatThrownBy(() -> codec.read(without("args"))).hasMessageContaining("args is required");
        assertThatThrownBy(() -> codec.read(without("createdAt"))).hasMessageContaining("createdAt is required");
        assertThatThrownBy(() -> codec.read(document(Map.of("args", List.of(1)))))
                .hasMessageContaining("args must be a JSON object");
        assertThatThrownBy(() -> codec.read(document(Map.of("labels", List.of(1)))))
                .hasMessageContaining("labels must be an array of strings");
        assertThatThrownBy(() -> codec.read(document(Map.of("metadata", Map.of("k", 1)))))
                .hasMessageContaining("metadata must map strings to strings");
        assertThatThrownBy(() -> codec.read(document(Map.of("maxRetries", 1.5))))
                .hasMessageContaining("maxRetries must be an integer");
        assertThatThrownBy(() -> codec.read(document(Map.of("maxRetries", 1L << 40))))
                .hasMessageContaining("maxRetries is out of range");
        assertThatThrownBy(() -> codec.read(document(Map.of("createdAt", "yesterday"))))
                .hasMessageContaining("createdAt must be an ISO-8601 UTC timestamp");
        assertThatThrownBy(() -> codec.read(document(Map.of("id", "6b8f2c1e-0d4a-4e8b-9f1a-2c3d4e5f6a7b"))))
                .hasMessageContaining("invalid job descriptor: job id must be a UUIDv7");
        assertThatThrownBy(() -> codec.read(document(Map.of("type", "has space"))))
                .hasMessageStartingWith("invalid job descriptor: type must be");
    }

    @Test
    void writeRefusesArgsThatAreNotAJsonObject() {
        JobDescriptor descriptor = new JobDescriptor(JobId.newId(), "t", "q", "n", "{not json}", List.of(),
                Map.of(), 0, Instant.parse("2026-12-21T10:15:30Z"));

        assertThatThrownBy(() -> codec.write(descriptor)).isInstanceOf(JsonMapperException.class);
    }

    private String document(Map<String, Object> overrides) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("schemaVersion", 1);
        fields.put("id", "01a29819-624b-7c3a-8f2e-4d1c9a7b6e50");
        fields.put("type", "t");
        fields.put("args", Map.of());
        fields.put("createdAt", "2026-12-21T10:15:30Z");
        fields.putAll(overrides);
        return mapper.toJson(fields);
    }

    private String without(String field) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("schemaVersion", 1);
        fields.put("id", "01a29819-624b-7c3a-8f2e-4d1c9a7b6e50");
        fields.put("type", "t");
        fields.put("args", Map.of());
        fields.put("createdAt", "2026-12-21T10:15:30Z");
        fields.remove(field);
        return mapper.toJson(fields);
    }
}
