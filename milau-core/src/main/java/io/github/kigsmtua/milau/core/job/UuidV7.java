package io.github.kigsmtua.milau.core.job;

import java.security.SecureRandom;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Generates RFC 9562 version 7 UUIDs: a 48-bit Unix millisecond timestamp, a 12-bit counter and 62
 * random bits.
 *
 * <p>The counter makes ids from this JVM strictly increasing, even within one millisecond. If more
 * than 4096 ids are made in one millisecond the counter carries into the timestamp, which then runs
 * slightly ahead of the clock (RFC 9562, section 6.2). Generation is lock-free.
 */
final class UuidV7 {

    private static final int COUNTER_BITS = 12;
    private static final long MAX_MILLIS = (1L << 48) - 1;
    private static final long VERSION_7 = 0x7L << COUNTER_BITS;
    private static final long VARIANT_RFC = 0x8000000000000000L;
    private static final long RANDOM_MASK = 0x3FFFFFFFFFFFFFFFL;

    /** The last {@code (millis << 12) | counter} handed out. */
    private static final AtomicLong LAST = new AtomicLong();
    private static final SecureRandom RANDOM = new SecureRandom();

    private UuidV7() {
    }

    static UUID next(long epochMillis) {
        if (epochMillis < 0 || epochMillis > MAX_MILLIS) {
            throw new IllegalArgumentException("timestamp out of UUIDv7 range: " + epochMillis);
        }
        long candidate = epochMillis << COUNTER_BITS;
        long state = LAST.updateAndGet(previous -> Math.max(previous + 1, candidate));
        long millis = state >>> COUNTER_BITS;
        long counter = state & ((1L << COUNTER_BITS) - 1);
        long mostSignificant = (millis << 16) | VERSION_7 | counter;
        long leastSignificant = (RANDOM.nextLong() & RANDOM_MASK) | VARIANT_RFC;
        return new UUID(mostSignificant, leastSignificant);
    }

    static long timestampMillis(UUID uuid) {
        return uuid.getMostSignificantBits() >>> 16;
    }
}
