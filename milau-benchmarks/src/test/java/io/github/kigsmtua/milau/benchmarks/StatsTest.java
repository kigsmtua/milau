package io.github.kigsmtua.milau.benchmarks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class StatsTest {

    @Test
    void takesNearestRankPercentilesOfUnsortedSamples() {
        var stats = Stats.of(IntStream.rangeClosed(1, 200).mapToDouble(i -> 201 - i).toArray());

        assertThat(stats.percentile(50)).isEqualTo(100);
        assertThat(stats.percentile(95)).isEqualTo(190);
        assertThat(stats.percentile(99)).isEqualTo(198);
        assertThat(stats.percentile(100)).isEqualTo(200).isEqualTo(stats.max());
        assertThat(stats.min()).isEqualTo(1);
    }

    @Test
    void takesTheMedianOfOddAndEvenCounts() {
        assertThat(Stats.of(3, 1, 2).median()).isEqualTo(2);
        assertThat(Stats.of(4, 1, 2, 3).median()).isEqualTo(2.5);
        assertThat(Stats.of(7).percentile(1)).isEqualTo(7);
    }

    @Test
    void refusesNoSamples() {
        assertThatThrownBy(Stats::of).isInstanceOf(IllegalArgumentException.class);
    }
}
