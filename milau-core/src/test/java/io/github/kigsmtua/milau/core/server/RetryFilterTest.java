package io.github.kigsmtua.milau.core.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobDescriptor;
import io.github.kigsmtua.milau.core.job.JobId;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;

class RetryFilterTest {

    private static final Instant NOW = Instant.parse("2026-12-21T10:00:00Z");
    private static final RuntimeException ERROR = new IllegalStateException("boom");

    @Test
    void theDelayGrowsExponentiallyUpToTheMaximum() {
        RetryFilter filter = RetryFilter.exponential(Duration.ofSeconds(1), Duration.ofSeconds(30))
                .withMultiplier(3);

        assertThat(List.of(1, 2, 3, 4, 50, Integer.MAX_VALUE).stream().map(filter::baseDelay).toList())
                .containsExactly(Duration.ofSeconds(1), Duration.ofSeconds(3), Duration.ofSeconds(9),
                        Duration.ofSeconds(27), Duration.ofSeconds(30), Duration.ofSeconds(30));
    }

    @Test
    void theDefaultsStartAtTenSecondsAndDoubleUpToAnHour() {
        RetryFilter filter = RetryFilter.defaults();

        assertThat(filter.baseDelay(1)).isEqualTo(Duration.ofSeconds(10));
        assertThat(filter.baseDelay(2)).isEqualTo(Duration.ofSeconds(20));
        assertThat(filter.baseDelay(10)).isEqualTo(Duration.ofHours(1));
    }

    @Test
    void jitterTakesAtMostItsFractionOffTheDelay() {
        RetryFilter filter = RetryFilter.exponential(Duration.ofSeconds(8), Duration.ofMinutes(1))
                .withJitter(0.5)
                .withRandom(new SplittableRandom(42));

        var delays = new HashSet<Duration>();
        for (int i = 0; i < 1000; i++) {
            Duration delay = filter.delay(1);
            assertThat(delay).isBetween(Duration.ofSeconds(4), Duration.ofSeconds(8));
            delays.add(delay);
        }
        assertThat(delays).as("jitter spreads the delays").hasSizeGreaterThan(100);
    }

    @Test
    void withoutJitterTheDelayIsExact() {
        RetryFilter filter = RetryFilter.exponential(Duration.ofSeconds(2), Duration.ofMinutes(1)).withJitter(0);

        assertThat(filter.delay(3)).isEqualTo(Duration.ofSeconds(8));
    }

    @Test
    void aFailedAttemptIsRetriedWhileTheJobHasRetriesLeft() {
        RetryFilter filter = RetryFilter.exponential(Duration.ofSeconds(1), Duration.ofMinutes(1))
                .withJitter(0);

        assertThat(filter.onFailure(processing(1, 2), ERROR, FailureDecision.fail()))
                .isEqualTo(FailureDecision.retryAfter(Duration.ofSeconds(1)));
        assertThat(filter.onFailure(processing(2, 2), ERROR, FailureDecision.fail()))
                .isEqualTo(FailureDecision.retryAfter(Duration.ofSeconds(2)));
        assertThat(filter.onFailure(processing(3, 2), ERROR, FailureDecision.fail()))
                .as("the last of maxRetries + 1 attempts")
                .isEqualTo(FailureDecision.fail());
        assertThat(filter.onFailure(processing(1, 0), ERROR, FailureDecision.fail()))
                .as("no retries allowed")
                .isEqualTo(FailureDecision.fail());
    }

    @Test
    void anEarlierRetryDecisionIsLeftAlone() {
        FailureDecision earlier = FailureDecision.retryAfter(Duration.ofMillis(5));

        assertThat(RetryFilter.defaults().onFailure(processing(1, 3), ERROR, earlier)).isSameAs(earlier);
    }

    @Test
    void invalidSettingsAreRefused() {
        Duration second = Duration.ofSeconds(1);
        assertThatThrownBy(() -> RetryFilter.exponential(second.negated(), second))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RetryFilter.exponential(second, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RetryFilter.defaults().withMultiplier(0.5))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RetryFilter.defaults().withMultiplier(Double.NaN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RetryFilter.defaults().withJitter(1.5))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RetryFilter.defaults().baseDelay(0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FailureDecision.retryAfter(second.negated()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RetryFilter.defaults().withRandom((RandomGenerator) null))
                .isInstanceOf(NullPointerException.class);
    }

    /** A job on its {@code attempt}-th attempt. */
    private static Job processing(int attempt, int maxRetries) {
        var descriptor = new JobDescriptor(JobId.newId(), "test.job", "default", "test", "{}", List.of(),
                Map.of(), maxRetries, NOW);
        Job job = Job.enqueued(descriptor);
        for (int i = 1; i < attempt; i++) {
            job = job.claim(NOW, "worker", Duration.ofSeconds(30)).enqueue(NOW, "again");
        }
        return job.claim(NOW, "worker", Duration.ofSeconds(30));
    }
}
