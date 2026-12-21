package io.github.kigsmtua.milau.core.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs the language-neutral cron conformance corpus, {@code docs/conformance/cron-v1.json}, which
 * every SDK must pass so that all of them compute the same slots.
 */
class CronConformanceTest {

    private static final JsonNode CORPUS = load();

    @TestFactory
    Stream<DynamicTest> nextSlots() {
        return CORPUS.get("next").values().stream().map(testCase -> dynamicTest(
                testCase.get("name").asString() + ": " + testCase.get("schedule").asString(), () -> {
                    JsonNode zone = testCase.get("zone");
                    Schedule schedule = Schedule.parse(testCase.get("schedule").asString(),
                            zone.isNull() ? null : ZoneId.of(zone.asString()));
                    Instant after = Instant.parse(testCase.get("after").asString());
                    var actual = new ArrayList<Instant>();
                    var expected = new ArrayList<Instant>();
                    for (JsonNode slot : testCase.get("expect").values()) {
                        expected.add(Instant.parse(slot.asString()));
                        after = schedule.nextAfter(after);
                        actual.add(after);
                    }
                    assertThat(actual).containsExactlyElementsOf(expected);
                }));
    }

    @TestFactory
    Stream<DynamicTest> invalidSchedules() {
        return CORPUS.get("invalid").values().stream().map(testCase -> dynamicTest(
                "'" + testCase.get("schedule").asString() + "' (" + testCase.get("why").asString() + ")",
                () -> assertThatThrownBy(() -> Schedule.parse(testCase.get("schedule").asString(), null))
                        .isInstanceOf(IllegalArgumentException.class)));
    }

    @TestFactory
    Stream<DynamicTest> theCorpusCoversEveryFeature() {
        List<String> schedules = CORPUS.get("next").values().stream().map(node -> node.get("schedule").asString())
                .toList();
        return Stream.of("L", "W", "#", "?", "/", "-", ",", "@", "PT").map(feature -> dynamicTest(feature,
                () -> assertThat(schedules).anySatisfy(schedule -> assertThat(schedule).contains(feature))));
    }

    private static JsonNode load() {
        try (InputStream in = CronConformanceTest.class.getResourceAsStream("/cron-v1.json")) {
            if (in == null) {
                throw new IllegalStateException("cron-v1.json is missing from the test classpath");
            }
            return JsonMapper.builder().build().readTree(in);
        } catch (IOException e) {
            throw new IllegalStateException("cannot read cron-v1.json", e);
        }
    }
}
