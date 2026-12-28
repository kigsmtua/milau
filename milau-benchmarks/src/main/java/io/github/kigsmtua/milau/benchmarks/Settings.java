package io.github.kigsmtua.milau.benchmarks;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * What to measure and for how long.
 *
 * @param storages the storages to measure
 * @param producers how many virtual threads enqueue at once, one enqueue measurement each
 * @param workers the server's worker counts, one processing and latency measurement each
 * @param iterations measured iterations of each throughput measurement, after one warm-up iteration
 * @param enqueueTime how long one enqueue iteration lasts
 * @param enqueueLimit the most jobs one enqueue iteration creates, which bounds memory
 * @param backlog how many jobs one processing iteration runs
 * @param jobTime how long a job of the "waiting" workload sleeps
 * @param rate jobs enqueued per second while measuring latency
 * @param latencyWarmup how long jobs arrive before their latency counts
 * @param latencyTime how long jobs arrive while their latency counts
 * @param pollIntervals the server's poll intervals, one latency measurement each
 */
record Settings(
        List<Backend.Kind> storages,
        List<Integer> producers,
        List<Integer> workers,
        int iterations,
        Duration enqueueTime,
        int enqueueLimit,
        int backlog,
        Duration jobTime,
        int rate,
        Duration latencyWarmup,
        Duration latencyTime,
        List<Duration> pollIntervals) {

    private static final String PREFIX = "benchmark.";

    /** The options and their defaults. Durations are in milliseconds. */
    private static final Map<String, String> DEFAULTS = Map.ofEntries(
            Map.entry("storages", "memory,postgres,redis,redis-everysec"),
            Map.entry("producers", "1,8,32"),
            Map.entry("workers", "8,32,128"),
            Map.entry("iterations", "5"),
            Map.entry("enqueueMillis", "2000"),
            Map.entry("enqueueLimit", "300000"),
            Map.entry("backlog", "5000"),
            Map.entry("jobMillis", "10"),
            Map.entry("rate", "200"),
            Map.entry("latencyWarmupMillis", "2000"),
            Map.entry("latencyMillis", "10000"),
            Map.entry("pollMillis", "1000,50"));

    /** Reads the options given as {@code benchmark.*} properties; the rest keep their defaults. */
    static Settings from(Map<String, String> properties) {
        Set<String> unknown = new TreeSet<>();
        properties.keySet().stream()
                .filter(key -> key.startsWith(PREFIX))
                .filter(key -> !DEFAULTS.containsKey(key.substring(PREFIX.length())))
                .forEach(unknown::add);
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException("unknown options " + unknown + "; the options are "
                    + new TreeSet<>(DEFAULTS.keySet()) + ", each prefixed with " + PREFIX);
        }
        var options = new Options(properties);
        return new Settings(
                options.list("storages").stream().map(Backend.Kind::of).toList(),
                options.positives("producers"),
                options.positives("workers"),
                options.positive("iterations"),
                options.millis("enqueueMillis"),
                options.positive("enqueueLimit"),
                options.positive("backlog"),
                options.millis("jobMillis"),
                options.positive("rate"),
                options.millis("latencyWarmupMillis"),
                options.millis("latencyMillis"),
                options.positives("pollMillis").stream().map(Duration::ofMillis).toList());
    }

    private record Options(Map<String, String> properties) {

        String text(String option) {
            return properties.getOrDefault(PREFIX + option, DEFAULTS.get(option));
        }

        List<String> list(String option) {
            return Arrays.stream(text(option).split(",")).map(String::strip).toList();
        }

        List<Integer> positives(String option) {
            return list(option).stream().map(value -> parse(option, value)).toList();
        }

        int positive(String option) {
            return parse(option, text(option));
        }

        Duration millis(String option) {
            return Duration.ofMillis(positive(option));
        }

        private static int parse(String option, String value) {
            int number;
            try {
                number = Integer.parseInt(value);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(PREFIX + option + " needs whole numbers, not " + value, e);
            }
            if (number <= 0) {
                throw new IllegalArgumentException(PREFIX + option + " must be positive, not " + value);
            }
            return number;
        }
    }
}
