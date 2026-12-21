package io.github.kigsmtua.milau.core.server;

import io.github.kigsmtua.milau.core.job.Job;
import java.time.Duration;
import java.util.Objects;
import java.util.random.RandomGenerator;

/**
 * Retries a failed job with exponential back-off and jitter, up to the job's own
 * {@link Job#maxRetries()}.
 *
 * <p>After failed attempt {@code n} the job is retried if {@code n <= maxRetries}, so a job runs at
 * most {@code maxRetries + 1} times. The delay before the retry starts at {@code initialDelay}, is
 * multiplied by {@code multiplier} after every attempt and never exceeds {@code maxDelay}:
 * {@code min(maxDelay, initialDelay * multiplier^(n - 1))}. Jitter then takes a random fraction of up
 * to {@code jitter} off the delay, so jobs that failed together do not all retry together. After the
 * last attempt the decision stays {@link FailureDecision#fail()} and the job moves to FAILED with the
 * error recorded.
 *
 * <pre>{@code
 * RetryFilter retries = RetryFilter.exponential(Duration.ofSeconds(1), Duration.ofMinutes(5))
 *         .withMultiplier(3)
 *         .withJitter(0.5);
 * }</pre>
 *
 * <p>Immutable and thread-safe.
 */
public final class RetryFilter implements JobFilter {

    /** The delay before the first retry by default. */
    public static final Duration DEFAULT_INITIAL_DELAY = Duration.ofSeconds(10);

    /** The longest delay between attempts by default. */
    public static final Duration DEFAULT_MAX_DELAY = Duration.ofHours(1);

    /** How much the delay grows after every attempt by default. */
    public static final double DEFAULT_MULTIPLIER = 2.0;

    /** The largest fraction of the delay jitter takes off by default. */
    public static final double DEFAULT_JITTER = 0.25;

    private static final RetryFilter DEFAULTS = new RetryFilter(DEFAULT_INITIAL_DELAY, DEFAULT_MAX_DELAY,
            DEFAULT_MULTIPLIER, DEFAULT_JITTER, RandomGenerator.getDefault());

    private final Duration initialDelay;
    private final Duration maxDelay;
    private final double multiplier;
    private final double jitter;
    private final RandomGenerator random;

    private RetryFilter(
            Duration initialDelay, Duration maxDelay, double multiplier, double jitter, RandomGenerator random) {
        Objects.requireNonNull(initialDelay, "initialDelay");
        Objects.requireNonNull(maxDelay, "maxDelay");
        if (initialDelay.isNegative()) {
            throw new IllegalArgumentException("initialDelay must not be negative: " + initialDelay);
        }
        if (maxDelay.compareTo(initialDelay) < 0) {
            throw new IllegalArgumentException(
                    "maxDelay " + maxDelay + " is shorter than initialDelay " + initialDelay);
        }
        if (!(multiplier >= 1.0) || Double.isInfinite(multiplier)) {
            throw new IllegalArgumentException("multiplier must be at least 1, got " + multiplier);
        }
        if (!(jitter >= 0.0 && jitter <= 1.0)) {
            throw new IllegalArgumentException("jitter must be between 0 and 1, got " + jitter);
        }
        this.initialDelay = initialDelay;
        this.maxDelay = maxDelay;
        this.multiplier = multiplier;
        this.jitter = jitter;
        this.random = Objects.requireNonNull(random, "random");
    }

    /**
     * Returns the default policy: the first retry after 10 seconds, the delay doubling after every
     * attempt up to an hour, and up to a quarter of it taken off as jitter.
     *
     * @return the default retry filter
     */
    public static RetryFilter defaults() {
        return DEFAULTS;
    }

    /**
     * Returns a policy with the given delays and the default multiplier and jitter.
     *
     * @param initialDelay the delay before the first retry; not negative
     * @param maxDelay the longest delay between attempts; at least {@code initialDelay}
     * @return the retry filter
     */
    public static RetryFilter exponential(Duration initialDelay, Duration maxDelay) {
        return new RetryFilter(initialDelay, maxDelay, DEFAULT_MULTIPLIER, DEFAULT_JITTER, DEFAULTS.random);
    }

    /**
     * Returns a copy whose delay grows by another factor after every attempt.
     *
     * @param newMultiplier at least 1; 1 retries at a fixed delay
     * @return the changed filter
     */
    public RetryFilter withMultiplier(double newMultiplier) {
        return new RetryFilter(initialDelay, maxDelay, newMultiplier, jitter, random);
    }

    /**
     * Returns a copy with another amount of jitter.
     *
     * @param newJitter the largest fraction of the delay to take off, from 0 (none) to 1
     * @return the changed filter
     */
    public RetryFilter withJitter(double newJitter) {
        return new RetryFilter(initialDelay, maxDelay, multiplier, newJitter, random);
    }

    /**
     * Returns a copy that draws its jitter from another random generator, for example a seeded one
     * in tests.
     *
     * @param newRandom the generator; it must be thread-safe if the filter is shared
     * @return the changed filter
     */
    public RetryFilter withRandom(RandomGenerator newRandom) {
        return new RetryFilter(initialDelay, maxDelay, multiplier, jitter, newRandom);
    }

    /**
     * Returns the delay before the retry that follows failed attempt {@code attempt}, before jitter.
     *
     * @param attempt the failed attempt, counting from 1
     * @return {@code min(maxDelay, initialDelay * multiplier^(attempt - 1))}
     */
    public Duration baseDelay(int attempt) {
        if (attempt < 1) {
            throw new IllegalArgumentException("attempts count from 1, got " + attempt);
        }
        double nanos = initialDelay.toNanos() * Math.pow(multiplier, attempt - 1);
        long maxNanos = maxDelay.toNanos();
        return nanos >= maxNanos ? maxDelay : Duration.ofNanos((long) nanos);
    }

    /**
     * Returns the delay before the retry that follows failed attempt {@code attempt}, with jitter.
     *
     * @param attempt the failed attempt, counting from 1
     * @return a delay between {@code baseDelay(attempt) * (1 - jitter)} and {@code baseDelay(attempt)}
     */
    public Duration delay(int attempt) {
        long base = baseDelay(attempt).toNanos();
        double fraction = jitter == 0.0 ? 0.0 : jitter * random.nextDouble();
        return Duration.ofNanos(base - (long) (base * fraction));
    }

    /** Retries a failed attempt while the job has retries left; leaves any other decision alone. */
    @Override
    public FailureDecision onFailure(Job job, Throwable failure, FailureDecision decision) {
        if (decision instanceof FailureDecision.Fail && job.attempt() <= job.maxRetries()) {
            return FailureDecision.retryAfter(delay(Math.max(1, job.attempt())));
        }
        return decision;
    }

    @Override
    public String toString() {
        return "RetryFilter[initialDelay=" + initialDelay + ", maxDelay=" + maxDelay
                + ", multiplier=" + multiplier + ", jitter=" + jitter + "]";
    }
}
