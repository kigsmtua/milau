package io.github.kigsmtua.milau.core.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class JobDescriptorTest {

    private static final Instant T0 = Instant.parse("2026-12-21T10:00:00Z");

    private static JobDescriptor with(String type, String queue, String name, String args) {
        return new JobDescriptor(JobId.newId(), type, queue, name, args, List.of(), Map.of(), 3, T0);
    }

    private static JobDescriptor with(List<String> labels, Map<String, String> metadata, int maxRetries) {
        return new JobDescriptor(JobId.newId(), "t", "q", "n", "{}", labels, metadata, maxRetries, T0);
    }

    private static void assertRefused(Runnable construction, String why) {
        assertThatThrownBy(construction::run).as(why).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void keepsValidFields() {
        JobId id = JobId.newId();
        var descriptor = new JobDescriptor(id, "email.send-welcome", "emails", "Welcome", "{\"a\":1}",
                List.of("x", "y"), Map.of("k", "v"), 5, T0);

        assertThat(descriptor.id()).isEqualTo(id);
        assertThat(descriptor.type()).isEqualTo("email.send-welcome");
        assertThat(descriptor.queue()).isEqualTo("emails");
        assertThat(descriptor.labels()).containsExactly("x", "y");
        assertThat(descriptor.metadata()).containsExactly(Map.entry("k", "v"));
        assertThat(descriptor.maxRetries()).isEqualTo(5);
    }

    @Test
    void typesAndQueuesAreIdentifiers() {
        assertThat(with("a", "b", "n", "{}").type()).isEqualTo("a");
        assertThat(with("Billing:Invoice.v2_send-now", "q-1.a_b:c", "n", "{}").queue())
                .isEqualTo("q-1.a_b:c");
        assertThat(with("t".repeat(128), "q", "n", "{}").type()).hasSize(128);
        for (String bad : List.of("", " ", "-leading", ".leading", "has space", "ünïcode", "slash/no")) {
            assertRefused(() -> with(bad, "q", "n", "{}"), "type " + bad);
            assertRefused(() -> with("t", bad, "n", "{}"), "queue " + bad);
        }
        assertRefused(() -> with("t".repeat(129), "q", "n", "{}"), "type too long");
        assertRefused(() -> with("t", "q".repeat(65), "n", "{}"), "queue too long");
    }

    @Test
    void namesAreNonBlankTextWithoutControlCharacters() {
        assertThat(with("t", "q", "Send the welcome mail to Zoë", "{}").name())
                .isEqualTo("Send the welcome mail to Zoë");
        assertRefused(() -> with("t", "q", " ", "{}"), "blank");
        assertRefused(() -> with("t", "q", "line\nbreak", "{}"), "control character");
        assertRefused(() -> with("t", "q", "n".repeat(257), "{}"), "too long");
        String emoji = "\uD83D\uDE00";
        assertThat(with("t", "q", emoji.repeat(256), "{}").name()).as("256 code points").hasSize(512);
        assertRefused(() -> with("t", "q", emoji.repeat(257), "{}"), "257 code points");
    }

    @Test
    void argsMustLookLikeAJsonObject() {
        assertThat(with("t", "q", "n", " {\"a\":[1,2]} ").args()).isEqualTo(" {\"a\":[1,2]} ");
        for (String bad : List.of("", "[]", "42", "\"text\"", "null")) {
            assertRefused(() -> with("t", "q", "n", bad), bad);
        }
    }

    @Test
    void labelsAreDeduplicatedInOrderAndLimited() {
        assertThat(with(List.of("b", "a", "b"), Map.of(), 0).labels()).containsExactly("b", "a");

        List<String> tooMany = IntStream.range(0, 17).mapToObj(i -> "l" + i).toList();
        assertRefused(() -> with(tooMany, Map.of(), 0), "too many");
        assertRefused(() -> with(List.of(""), Map.of(), 0), "blank");
        assertRefused(() -> with(List.of("l".repeat(65)), Map.of(), 0), "too long");
    }

    @Test
    void metadataIsSortedByKeyAndLimited() {
        var metadata = new HashMap<String, String>();
        metadata.put("zeta", "1");
        metadata.put("alpha", "2");
        JobDescriptor descriptor = with(List.of(), metadata, 0);

        assertThat(descriptor.metadata().keySet()).containsExactly("alpha", "zeta");
        assertThatThrownBy(() -> descriptor.metadata().put("x", "y"))
                .isInstanceOf(UnsupportedOperationException.class);

        var tooMany = new HashMap<String, String>();
        IntStream.range(0, 65).forEach(i -> tooMany.put("k" + i, "v"));
        assertRefused(() -> with(List.of(), tooMany, 0), "too many");
        assertRefused(() -> with(List.of(), Map.of("k", "v".repeat(4097)), 0), "value too long");
        assertRefused(() -> with(List.of(), Map.of(" ", "v"), 0), "blank key");
    }

    @Test
    void maxRetriesIsBetweenZeroAndOneHundred() {
        assertThat(with(List.of(), Map.of(), 0).maxRetries()).isZero();
        assertThat(with(List.of(), Map.of(), 100).maxRetries()).isEqualTo(100);
        assertRefused(() -> with(List.of(), Map.of(), -1), "negative");
        assertRefused(() -> with(List.of(), Map.of(), 101), "above the limit");
    }

    @Test
    void copiesItsCollections() {
        var labels = new ArrayList<>(List.of("a"));
        JobDescriptor descriptor = with(labels, Map.of(), 0);
        labels.add("b");

        assertThat(descriptor.labels()).containsExactly("a");
    }

    @Test
    void keepsCreatedAtToTheMicrosecond() {
        var descriptor = new JobDescriptor(JobId.newId(), "t", "q", "n", "{}", List.of(), Map.of(), 0,
                Instant.parse("2026-12-21T10:00:00.123456789Z"));

        assertThat(descriptor.createdAt()).isEqualTo(Instant.parse("2026-12-21T10:00:00.123456Z"));
    }
}
