package io.github.kigsmtua.milau.storage.redis;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import redis.clients.jedis.RedisClient;

/** Talks to a throwaway Redis container, never to a server on the host. */
@Testcontainers
class RedisStorageSmokeTest {

    private static final int REDIS_PORT = 6379;

    @Container
    private static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:8-alpine")).withExposedPorts(REDIS_PORT);

    @Test
    void connectsToRedisInAContainer() {
        try (var redis = RedisClient.builder()
                .hostAndPort(REDIS.getHost(), REDIS.getMappedPort(REDIS_PORT))
                .build()) {
            assertThat(redis.ping()).isEqualTo("PONG");
        }
        assertThat(RedisStorage.ARTIFACT_ID).isEqualTo("milau-storage-redis");
    }
}
