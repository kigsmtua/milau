package io.github.kigsmtua.milau.benchmarks;

import java.util.Arrays;

/** Order statistics over a set of samples. */
final class Stats {

    private final double[] sorted;

    private Stats(double[] sorted) {
        if (sorted.length == 0) {
            throw new IllegalArgumentException("no samples");
        }
        this.sorted = sorted;
    }

    static Stats of(double... samples) {
        double[] sorted = samples.clone();
        Arrays.sort(sorted);
        return new Stats(sorted);
    }

    /** The nearest-rank percentile: the smallest sample that at least {@code percent} % do not exceed. */
    double percentile(double percent) {
        if (percent <= 0 || percent > 100) {
            throw new IllegalArgumentException("percent must be in (0, 100], not " + percent);
        }
        return sorted[(int) Math.ceil(percent / 100 * sorted.length) - 1];
    }

    double median() {
        int middle = sorted.length / 2;
        return sorted.length % 2 == 1 ? sorted[middle] : (sorted[middle - 1] + sorted[middle]) / 2;
    }

    double min() {
        return sorted[0];
    }

    double max() {
        return sorted[sorted.length - 1];
    }

    int count() {
        return sorted.length;
    }
}
