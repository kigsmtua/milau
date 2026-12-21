package io.github.kigsmtua.milau.storage.redis;

import io.github.kigsmtua.milau.core.storage.JobStorageException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

/** Reading script replies, and the epoch-microsecond times the scripts compare and score by. */
final class Replies {

    private Replies() {
    }

    /** An array reply. */
    static List<?> list(Object reply) {
        if (reply instanceof List<?> list) {
            return list;
        }
        throw new JobStorageException("Redis replied " + reply + " where Milau expected an array");
    }

    /** A bulk string in an array reply; null for a missing hash field. */
    static String string(List<?> reply, int index) {
        Object value = reply.get(index);
        if (value == null || value instanceof String) {
            return (String) value;
        }
        throw new JobStorageException("Redis replied " + value + " where Milau expected a string");
    }

    /** An integer reply. */
    static long number(Object reply) {
        if (reply instanceof Long value) {
            return value;
        }
        throw new JobStorageException("Redis replied " + reply + " where Milau expected an integer");
    }

    /** An instant as epoch microseconds, the precision Milau keeps every time at. */
    static String micros(Instant instant) {
        return Long.toString(ChronoUnit.MICROS.between(Instant.EPOCH, instant.truncatedTo(ChronoUnit.MICROS)));
    }

    /** The instant of epoch microseconds written by {@link #micros}. */
    static Instant instant(String micros) {
        return Instant.EPOCH.plus(Long.parseLong(micros), ChronoUnit.MICROS);
    }
}
