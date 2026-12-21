package io.github.kigsmtua.milau.spring.boot;

import io.github.kigsmtua.milau.core.json.JsonMapper;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import io.github.kigsmtua.milau.spring.boot.MilauProperties.StorageType;
import io.github.kigsmtua.milau.storage.postgres.PostgresJobStorage;
import io.github.kigsmtua.milau.storage.redis.RedisJobStorage;
import java.util.Locale;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import redis.clients.jedis.UnifiedJedis;

/**
 * The storage providers {@link MilauAutoConfiguration} chooses from, in order of preference. Each
 * creates the {@link JobStorage} bean only if none exists yet, so an application's own JobStorage
 * bean wins.
 */
final class MilauStorageConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(MilauStorageConfiguration.class);

    private MilauStorageConfiguration() {
    }

    /** PostgreSQL, through the application's DataSource. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(PostgresJobStorage.class)
    @ConditionalOnMissingBean(JobStorage.class)
    @ConditionalOnMilauStorage(StorageType.POSTGRES)
    static class Postgres {

        @Bean
        PostgresJobStorage milauJobStorage(ObjectProvider<DataSource> dataSources, MilauProperties properties,
                JsonMapper jsonMapper) {
            DataSource dataSource = dataSources.getIfUnique();
            if (dataSource == null) {
                throw new IllegalStateException("Milau's PostgreSQL storage needs exactly one DataSource bean, or a "
                        + "@Primary one; define it, or define a JobStorage bean of your own");
            }
            MilauProperties.Postgres postgres = properties.getStorage().getPostgres();
            PostgresJobStorage storage = PostgresJobStorage.builder(dataSource)
                    .schema(postgres.getSchema())
                    .applyMigrations(postgres.isApplyMigrations())
                    .jsonMapper(jsonMapper)
                    .build();
            LOG.info("Milau keeps jobs in PostgreSQL, schema {}", storage.schema());
            return storage;
        }
    }

    /** Redis, through the application's UnifiedJedis or Spring Data Redis connection factory. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(RedisJobStorage.class)
    @ConditionalOnMissingBean(JobStorage.class)
    @ConditionalOnMilauStorage(StorageType.REDIS)
    static class Redis {

        @Bean
        RedisJobStorage milauJobStorage(ObjectProvider<UnifiedJedis> clients,
                ObjectProvider<MilauRedisClient> ownClient, MilauProperties properties, JsonMapper jsonMapper) {
            UnifiedJedis client = clients.getIfUnique();
            if (client == null) {
                MilauRedisClient own = ownClient.getIfAvailable();
                if (own == null) {
                    throw new IllegalStateException("Milau's Redis storage needs a Jedis UnifiedJedis bean, such as "
                            + "a RedisClient, or a Spring Data Redis connection factory; define one, or define a "
                            + "JobStorage bean of your own");
                }
                client = own.client();
            }
            RedisJobStorage storage = RedisJobStorage.builder(client)
                    .keyPrefix(properties.getStorage().getRedis().getKeyPrefix())
                    .jsonMapper(jsonMapper)
                    .build();
            LOG.info("Milau keeps jobs in Redis, under key prefix {}", storage.keyPrefix());
            return storage;
        }

        /** A Jedis client of Milau's own, to the server a Spring Data Redis connection factory talks to. */
        @Configuration(proxyBeanMethods = false)
        @ConditionalOnClass(RedisConnectionFactory.class)
        @ConditionalOnMissingBean(UnifiedJedis.class)
        @ConditionalOnBean(RedisConnectionFactory.class)
        static class FromSpringDataRedis {

            @Bean
            MilauRedisClient milauRedisClient(RedisConnectionFactory connectionFactory, MilauProperties properties) {
                return SpringDataRedisClients.create(connectionFactory, properties.getStorage().getRedis());
            }
        }
    }

    /** In memory: for tests and trying Milau out. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnMissingBean(JobStorage.class)
    @ConditionalOnMilauStorage(StorageType.MEMORY)
    static class InMemory {

        @Bean
        InMemoryJobStorage milauJobStorage(MilauProperties properties) {
            if (properties.getStorage().getType() == StorageType.MEMORY) {
                LOG.info("Milau keeps jobs in memory");
            } else {
                LOG.warn("Milau keeps jobs in memory: they are lost when the application stops, and other "
                        + "instances do not see them. Add milau-storage-postgres and a DataSource, or "
                        + "milau-storage-redis and a Redis client, or set milau.storage.type=memory to keep "
                        + "them in memory on purpose.");
            }
            return new InMemoryJobStorage();
        }
    }

    /** {@code milau.storage.type} names a provider whose module is not on the classpath. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnMissingBean(JobStorage.class)
    static class Unavailable {

        @Bean
        JobStorage milauJobStorage(MilauProperties properties) {
            StorageType type = properties.getStorage().getType();
            throw new IllegalStateException("milau.storage.type is " + type.name().toLowerCase(Locale.ROOT)
                    + ", but milau-storage-" + type.name().toLowerCase(Locale.ROOT) + " is not on the classpath");
        }
    }
}
