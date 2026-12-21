package io.github.kigsmtua.milau.core.json;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.job.JobFailure;
import io.github.kigsmtua.milau.core.job.StateChange;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JobRecordJsonTest {

    private static final Instant AT = Instant.parse("2026-01-01T00:00:00.123456Z");

    private final JobRecordJson codec = new JobRecordJson(new JacksonJsonMapper());

    @Test
    void everyKindOfStateChangeRoundTrips() {
        List<StateChange> history = List.of(
                new StateChange.Scheduled(AT, AT.plusSeconds(60), "created"),
                new StateChange.Enqueued(AT.plusSeconds(60), "scheduled time reached"),
                new StateChange.Processing(AT.plusSeconds(60), "worker-1", 1),
                new StateChange.Failed(AT.plusSeconds(61), new JobFailure("java.lang.IllegalStateException", "boom",
                        "at x\u0000y")),
                new StateChange.Enqueued(AT.plusSeconds(62), "retried by hand"),
                new StateChange.Processing(AT.plusSeconds(63), "worker-2", 2),
                new StateChange.Succeeded(AT.plusSeconds(64)),
                new StateChange.Deleted(AT.plusSeconds(65), "cleanup"));

        String json = codec.writeHistory(history);

        assertThat(json).startsWith("[{\"state\":\"SCHEDULED\",\"at\":\"2026-01-01T00:00:00.123456Z\"");
        assertThat(codec.readHistory(json)).isEqualTo(history);
    }

    @Test
    void metadataAndStringListsRoundTripInOrder() {
        Map<String, String> metadata = Map.of("origin", "test", "trace", "x\u0000y");
        List<String> labels = List.of("b", "a", "tenant:acme");

        assertThat(codec.readMetadata(codec.writeMetadata(metadata))).isEqualTo(metadata);
        assertThat(codec.readStrings(codec.writeStrings(labels))).containsExactlyElementsOf(labels);
        assertThat(codec.readStrings("[]")).isEmpty();
    }

    @Test
    void refusesJsonOfTheWrongShape() {
        assertThatThrownBy(() -> codec.readHistory("{}")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> codec.readHistory("[{\"state\":\"ENQUEUED\"}]"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> codec.readHistory("[{\"state\":\"FAILED\",\"at\":\"2026-01-01T00:00:00Z\"}]"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> codec.readMetadata("{\"n\":1}")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> codec.readStrings("[1]")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> codec.readStrings("\"a\"")).isInstanceOf(IllegalArgumentException.class);
    }
}
