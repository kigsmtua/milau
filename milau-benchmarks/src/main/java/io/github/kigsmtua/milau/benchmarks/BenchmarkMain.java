package io.github.kigsmtua.milau.benchmarks;

import io.github.kigsmtua.milau.core.storage.JobStorage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Runs every measurement on every storage, and writes {@code results.md} (the tables of
 * {@code docs/benchmarks.md}) and {@code results.csv} (every iteration) to the directory given.
 */
public final class BenchmarkMain {

    private static final Duration NO_WORK = Duration.ZERO;

    private final Settings settings;
    private final List<String> environment = new ArrayList<>();
    private final List<String> enqueueRows = new ArrayList<>();
    private final List<String> processingRows = new ArrayList<>();
    private final List<String> latencyRows = new ArrayList<>();
    private final List<String> csv = new ArrayList<>(
            List.of("storage,measurement,concurrency,iteration,value,unit"));

    private BenchmarkMain(Settings settings) {
        this.settings = settings;
    }

    /**
     * Runs the benchmarks that the {@code benchmark.*} system properties describe.
     *
     * @param args the directory to write the results to
     * @throws Exception if a measurement fails or loses a job
     */
    public static void main(String[] args) throws Exception {
        var properties = System.getProperties().stringPropertyNames().stream()
                .collect(Collectors.toMap(name -> name, System::getProperty));
        run(Settings.from(properties), Path.of(args[0]));
    }

    /** Runs the measurements and returns the report it wrote to {@code results.md}. */
    static String run(Settings settings, Path output) throws Exception {
        var benchmark = new BenchmarkMain(settings);
        boolean docker = settings.storages().stream().anyMatch(kind -> kind != Backend.Kind.MEMORY);
        Environment.describe(docker).forEach(benchmark::environment);
        for (Backend.Kind kind : settings.storages()) {
            try (Backend backend = kind.open()) {
                benchmark.environment(kind.title(), backend.describe());
                benchmark.enqueue(kind, backend);
                benchmark.process(kind, backend, "no-op", NO_WORK);
                benchmark.process(kind, backend, settings.jobTime().toMillis() + " ms", settings.jobTime());
                benchmark.latency(kind, backend);
            }
        }
        String report = benchmark.report();
        Files.createDirectories(output);
        Files.writeString(output.resolve("results.md"), report);
        Files.writeString(output.resolve("results.csv"), String.join("\n", benchmark.csv) + "\n");
        System.out.println("\n" + report + "\nWritten to " + output);
        return report;
    }

    private void environment(String name, String value) {
        environment.add("| " + name + " | " + value + " |");
    }

    // ---------------------------------------------------------------- measurements

    private void enqueue(Backend.Kind kind, Backend backend) throws Exception {
        for (int producers : settings.producers()) {
            enqueue(kind, backend, "enqueue", producers, storage -> Scenarios.enqueue(
                    storage, producers, settings.enqueueTime(), settings.enqueueLimit()));
        }
        enqueue(kind, backend, "enqueueAll", 1, storage -> Scenarios.enqueueInBulk(
                storage, settings.enqueueTime(), settings.enqueueLimit()));
    }

    private void enqueue(Backend.Kind kind, Backend backend, String call, int producers,
            Iteration<Scenarios.Enqueued> iteration) throws Exception {
        var results = repeat(backend, iteration);
        var rates = results.stream().mapToDouble(Scenarios.Enqueued::jobsPerSecond).toArray();
        var calls = Stats.of(results.stream()
                .flatMapToDouble(result -> Arrays.stream(result.callMillis()))
                .toArray());
        record(kind, call, producers, rates, "jobs/s");
        enqueueRows.add(row(kind.title(), "`" + call + "`", producers, median(rates), range(rates),
                latency(calls.percentile(50)), latency(calls.percentile(99))));
    }

    private void process(Backend.Kind kind, Backend backend, String job, Duration jobTime) throws Exception {
        for (int workers : settings.workers()) {
            var rates = repeat(backend,
                    storage -> Scenarios.process(storage, workers, settings.backlog(), jobTime))
                    .stream().mapToDouble(Double::doubleValue).toArray();
            record(kind, "process " + job, workers, rates, "jobs/s");
            String ceiling = jobTime.isZero() ? "–" : rate(workers * 1000.0 / jobTime.toMillis());
            processingRows.add(row(kind.title(), job, workers, median(rates), range(rates), ceiling));
        }
    }

    private void latency(Backend.Kind kind, Backend backend) throws Exception {
        for (Duration poll : settings.pollIntervals()) {
            for (int workers : settings.workers()) {
                System.gc();
                var latencies = Stats.of(Scenarios.latency(backend.fresh(), workers, poll, settings.rate(),
                        settings.latencyWarmup(), settings.latencyTime()));
                String name = "latency poll " + poll.toMillis() + " ms ";
                for (double percent : new double[] {50, 95, 99, 100}) {
                    record(kind, name + "p" + (int) percent, workers,
                            new double[] {latencies.percentile(percent)}, "ms");
                }
                latencyRows.add(row(kind.title(), poll.toMillis() + " ms", workers,
                        latency(latencies.percentile(50)), latency(latencies.percentile(95)),
                        latency(latencies.percentile(99)), latency(latencies.max())));
            }
        }
    }

    @FunctionalInterface
    private interface Iteration<T> {
        T run(JobStorage storage) throws Exception;
    }

    /** Runs one iteration to warm up, which is thrown away, then the measured ones. */
    private <T> List<T> repeat(Backend backend, Iteration<T> iteration) throws Exception {
        var results = new ArrayList<T>();
        for (int i = 0; i <= settings.iterations(); i++) {
            JobStorage storage = backend.fresh();
            // The last iteration's jobs are garbage now; collect them outside the measurement.
            System.gc();
            T result = iteration.run(storage);
            if (i > 0) {
                results.add(result);
            }
        }
        return results;
    }

    // ---------------------------------------------------------------- results

    private void record(Backend.Kind kind, String measurement, int concurrency, double[] values, String unit) {
        for (int i = 0; i < values.length; i++) {
            csv.add(String.format(Locale.ROOT, "%s,%s,%d,%d,%.3f,%s", kind.name().toLowerCase(Locale.ROOT),
                    measurement, concurrency, i + 1, values[i], unit));
        }
        System.out.printf(Locale.ROOT, "%-26s %-24s x%-4d %12.1f %s%n", kind.title(), measurement, concurrency,
                Stats.of(values).median(), unit);
    }

    private String report() {
        return table("Environment", "| | |", 2, 0, environment)
                + table("Enqueue throughput",
                        "| Storage | Call | Producers | Jobs/s | Range | Call p50 (ms) | Call p99 (ms) |",
                        7, 2, enqueueRows)
                + table("Processing throughput",
                        "| Storage | Job | Workers | Jobs/s | Range | Ceiling |", 6, 2, processingRows)
                + table("Latency from enqueue to start",
                        "| Storage | Poll interval | Workers | p50 (ms) | p95 (ms) | p99 (ms) | Max (ms) |",
                        7, 1, latencyRows);
    }

    /** A Markdown table whose columns after the first {@code textColumns} are right-aligned. */
    private static String table(String title, String header, int columns, int textColumns, List<String> rows) {
        var rule = new StringBuilder("|");
        for (int i = 0; i < columns; i++) {
            rule.append(textColumns == 0 || i < textColumns ? "---|" : "---:|");
        }
        return "## " + title + "\n\n" + header + "\n" + rule + "\n" + String.join("\n", rows) + "\n\n";
    }

    private static String row(Object... cells) {
        return Arrays.stream(cells).map(String::valueOf).collect(Collectors.joining(" | ", "| ", " |"));
    }

    private static String median(double[] rates) {
        return rate(Stats.of(rates).median());
    }

    private static String range(double[] rates) {
        var stats = Stats.of(rates);
        return rate(stats.min()) + " – " + rate(stats.max());
    }

    /** Three significant digits: the runs do not repeat more closely than that. */
    private static String rate(double jobsPerSecond) {
        double step = Math.pow(10, Math.max(0, Math.floor(Math.log10(jobsPerSecond)) - 2));
        return String.format(Locale.ROOT, "%,d", Math.round(Math.round(jobsPerSecond / step) * step));
    }

    private static String latency(double millis) {
        return String.format(Locale.ROOT, millis < 0.1 ? "%.3f" : millis < 100 ? "%.1f" : "%.0f", millis);
    }
}
