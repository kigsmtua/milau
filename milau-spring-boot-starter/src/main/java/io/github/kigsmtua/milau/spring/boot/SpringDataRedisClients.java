package io.github.kigsmtua.milau.spring.boot;

import java.time.Duration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.jedis.JedisConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.util.ClassUtils;
import redis.clients.jedis.ConnectionPoolConfig;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.RedisClient;
import redis.clients.jedis.SslOptions;

/**
 * Opens a Jedis client to the Redis server a Spring Data Redis connection factory talks to. Milau's
 * Redis storage speaks Jedis, while Spring Boot's default Redis client is Lettuce, so Milau reads the
 * factory's standalone settings (host, port, database, credentials, SSL, client name and timeout) and
 * opens a pool of its own. Sentinel, cluster and socket setups are not translated: define a
 * {@code UnifiedJedis} bean for those.
 */
final class SpringDataRedisClients {

    private static final boolean JEDIS_FACTORY_PRESENT = ClassUtils.isPresent(
            "org.springframework.data.redis.connection.jedis.JedisConnectionFactory",
            SpringDataRedisClients.class.getClassLoader());

    private static final boolean LETTUCE_PRESENT = ClassUtils.isPresent(
            "io.lettuce.core.RedisClient", SpringDataRedisClients.class.getClassLoader());

    private SpringDataRedisClients() {
    }

    static MilauRedisClient create(RedisConnectionFactory factory, MilauProperties.Redis properties) {
        Endpoint endpoint = null;
        if (JEDIS_FACTORY_PRESENT) {
            endpoint = JedisFactories.endpoint(factory);
        }
        if (endpoint == null && LETTUCE_PRESENT) {
            endpoint = LettuceFactories.endpoint(factory);
        }
        if (endpoint == null) {
            throw new IllegalStateException("Milau cannot read the Redis settings of a "
                    + factory.getClass().getName() + "; define a Jedis UnifiedJedis bean for Milau's Redis storage");
        }
        return new MilauRedisClient(endpoint.open(properties));
    }

    /** What Milau needs to open a Jedis client to a standalone Redis server. */
    record Endpoint(RedisStandaloneConfiguration standalone, boolean ssl, String clientName, Duration timeout) {

        RedisClient open(MilauProperties.Redis properties) {
            var config = DefaultJedisClientConfig.builder()
                    .database(standalone.getDatabase())
                    .timeoutMillis(Math.toIntExact(timeout.toMillis()))
                    .clientName(clientName);
            if (ssl) {
                // The JVM's default trust store, with host name verification.
                config.sslOptions(SslOptions.defaults());
            }
            if (standalone.getUsername() != null) {
                config.user(standalone.getUsername());
            }
            standalone.getPassword().toOptional().ifPresent(password -> config.password(new String(password)));
            var pool = new ConnectionPoolConfig();
            pool.setMaxTotal(properties.getMaxConnections());
            pool.setMaxIdle(properties.getMaxConnections());
            // A pool that waits forever busy-spins the virtual threads waiting on it.
            pool.setMaxWait(properties.getMaxWait());
            return RedisClient.builder()
                    .hostAndPort(standalone.getHostName(), standalone.getPort())
                    .clientConfig(config.build())
                    .poolConfig(pool)
                    .build();
        }

        static Endpoint standalone(String factory, boolean sentinel, boolean cluster, boolean socket,
                RedisStandaloneConfiguration standalone, boolean ssl, String clientName, Duration timeout) {
            if (sentinel || cluster || socket) {
                throw new IllegalStateException("the " + factory + " talks to Redis "
                        + (sentinel ? "Sentinel" : cluster ? "Cluster" : "over a Unix socket")
                        + ", which Milau does not translate; define a Jedis UnifiedJedis bean, such as a "
                        + "RedisSentinelClient or RedisClusterClient, for Milau's Redis storage");
            }
            return new Endpoint(standalone, ssl, clientName, timeout);
        }
    }

    /** Reads a {@link JedisConnectionFactory}; loaded only when Spring Data Redis's Jedis support is there. */
    private static final class JedisFactories {

        static Endpoint endpoint(RedisConnectionFactory factory) {
            if (!(factory instanceof JedisConnectionFactory jedis)) {
                return null;
            }
            return Endpoint.standalone("JedisConnectionFactory", jedis.getSentinelConfiguration() != null,
                    jedis.getClusterConfiguration() != null, false, jedis.getStandaloneConfiguration(),
                    jedis.isUseSsl(), jedis.getClientName(), Duration.ofMillis(jedis.getTimeout()));
        }
    }

    /** Reads a {@link LettuceConnectionFactory}; loaded only when Lettuce is there. */
    private static final class LettuceFactories {

        static Endpoint endpoint(RedisConnectionFactory factory) {
            if (!(factory instanceof LettuceConnectionFactory lettuce)) {
                return null;
            }
            return Endpoint.standalone("LettuceConnectionFactory", lettuce.getSentinelConfiguration() != null,
                    lettuce.getClusterConfiguration() != null, lettuce.getSocketConfiguration() != null,
                    lettuce.getStandaloneConfiguration(), lettuce.isUseSsl(), lettuce.getClientName(),
                    Duration.ofMillis(lettuce.getTimeout()));
        }
    }
}
