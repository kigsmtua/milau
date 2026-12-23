package io.github.kigsmtua.milau.core.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class JobLogLineTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00.123456789Z");

    @Test
    void cutsALongMessageByCodePointsAndMarksIt() {
        String longest = "🚀".repeat(JobConstraints.MAX_LOG_MESSAGE_LENGTH);

        assertThat(line(longest).message()).isEqualTo(longest);
        String cut = line(longest + "x").message();
        assertThat(cut.codePointCount(0, cut.length())).isEqualTo(JobConstraints.MAX_LOG_MESSAGE_LENGTH);
        assertThat(cut).startsWith("🚀🚀").endsWith("🚀… [truncated]");
        assertThat(line("y".repeat(10_000_000)).message()).hasSize(JobConstraints.MAX_LOG_MESSAGE_LENGTH);
    }

    @Test
    void replacesCharactersNotEveryStoreCanHold() {
        assertThat(line("a\u0000b\ud83dc\ude80 🚀").message()).isEqualTo("a\ufffdb\ufffdc\ufffd 🚀");
    }

    @Test
    void refusesInvalidLines() {
        assertThat(line("x").at()).isEqualTo(Instant.parse("2026-01-01T00:00:00.123456Z"));
        assertThatThrownBy(() -> line("x").withSequence(-1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> JobLogLine.of(0, NOW, JobLogLevel.INFO, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JobLogLine(1, 1, NOW, JobLogLevel.INFO,
                "x".repeat(JobConstraints.MAX_LOG_MESSAGE_LENGTH + 1))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void progressIsAWholePercentageThatReaches100OnlyWhenDone() {
        assertThat(new JobProgress(1, 0, 3, NOW).percent()).isZero();
        assertThat(new JobProgress(1, 2, 3, NOW).percent()).isEqualTo(66);
        assertThat(new JobProgress(1, Long.MAX_VALUE - 1, Long.MAX_VALUE, NOW).percent()).isEqualTo(99);
        assertThat(new JobProgress(1, 3, 3, NOW).percent()).isEqualTo(100);
        assertThat(new JobProgress(1, 0, 0, NOW).percent()).isEqualTo(100);
        assertThatThrownBy(() -> new JobProgress(1, 4, 3, NOW)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JobProgress(1, -1, 3, NOW)).isInstanceOf(IllegalArgumentException.class);
    }

    private static JobLogLine line(String message) {
        return JobLogLine.of(1, NOW, JobLogLevel.INFO, message);
    }
}
