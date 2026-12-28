package io.github.kigsmtua.milau.benchmarks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Keeps the harness working without measuring anything: a tiny run in memory, with no Docker. */
class BenchmarkMainTest {

    @Test
    void runsEveryMeasurementAndWritesTheResults(@TempDir Path output) throws Exception {
        var settings = Settings.from(Map.ofEntries(
                Map.entry("benchmark.storages", "memory"),
                Map.entry("benchmark.producers", "2"),
                Map.entry("benchmark.workers", "4"),
                Map.entry("benchmark.iterations", "2"),
                Map.entry("benchmark.enqueueMillis", "50"),
                Map.entry("benchmark.enqueueLimit", "1000"),
                Map.entry("benchmark.backlog", "50"),
                Map.entry("benchmark.jobMillis", "1"),
                Map.entry("benchmark.rate", "100"),
                Map.entry("benchmark.latencyWarmupMillis", "50"),
                Map.entry("benchmark.latencyMillis", "200"),
                Map.entry("benchmark.pollMillis", "20")));

        String report = BenchmarkMain.run(settings, output);

        assertThat(output.resolve("results.md")).hasContent(report);
        assertThat(report)
                .contains("| In-memory | `enqueue` | 2 |")
                .contains("| In-memory | `enqueueAll` | 1 |")
                .contains("| In-memory | no-op | 4 |")
                .contains("| In-memory | 1 ms | 4 |")
                .contains("| In-memory | 20 ms | 4 |");
        // A header, two iterations of four throughput measurements, and four percentiles.
        assertThat(Files.readAllLines(output.resolve("results.csv"))).hasSize(1 + 2 * 4 + 4);
    }

    @Test
    void refusesOptionsItDoesNotKnow() {
        assertThatThrownBy(() -> Settings.from(Map.of("benchmark.worker", "8")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("benchmark.worker");
        assertThatThrownBy(() -> Settings.from(Map.of("benchmark.storages", "mysql")))
                .hasMessageContaining("mysql");
        assertThatThrownBy(() -> Settings.from(Map.of("benchmark.workers", "0")))
                .hasMessageContaining("positive");
    }
}
