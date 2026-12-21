package io.github.kigsmtua.milau.spring.boot;

import java.util.Objects;
import redis.clients.jedis.UnifiedJedis;

/**
 * A Jedis client Milau opened itself, to the Redis server a Spring Data Redis connection factory
 * talks to. It is not a {@link UnifiedJedis} bean, so it does not change which client the
 * application's own beans get. Closed with the application context.
 */
final class MilauRedisClient implements AutoCloseable {

    private final UnifiedJedis client;

    MilauRedisClient(UnifiedJedis client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    UnifiedJedis client() {
        return client;
    }

    @Override
    public void close() {
        client.close();
    }
}
