package io.github.kigsmtua.milau.spring.boot;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kigsmtua.milau.core.client.JobClient;
import io.github.kigsmtua.milau.spring.boot.TestBeans.Greet;
import io.github.kigsmtua.milau.spring.boot.TestBeans.GreetHandler;
import io.github.kigsmtua.milau.storage.redis.RedisJobStorage;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisSentinelConfiguration;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.jedis.JedisConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.testcontainers.containers.GenericContainer;
import redis.clients.jedis.RedisClient;
import redis.clients.jedis.UnifiedJedis;

class RedisStorageAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(MilauAutoConfiguration.class))
            .withUserConfiguration(GreetConfig.class)
            .withPropertyValues("milau.background-job-server.poll-interval=50ms");

    @Test
    void choosesRedisWhenThereIsAJedisClientAndRunsJobsOnIt() {
        String prefix = TestServices.uniqueName("starter");
        runner.withUserConfiguration(RedisClientConfig.class)
                .withPropertyValues("milau.storage.redis.key-prefix=" + prefix)
                .run(context -> {
                    assertThat(context).hasSingleBean(RedisJobStorage.class).doesNotHaveBean(MilauRedisClient.class);
                    assertThat(context.getBean(RedisJobStorage.class).keyPrefix()).isEqualTo(prefix);
                    assertGreets(context.getBean(JobClient.class), context.getBean(GreetHandler.class));
                });
    }

    @Test
    void opensAJedisClientToTheServerOfSpringBootsRedisConnection() {
        GenericContainer<?> redis = TestServices.redis();
        runner.withConfiguration(AutoConfigurationClasses.redis())
                .withPropertyValues(
                        "spring.data.redis.host=" + redis.getHost(),
                        "spring.data.redis.port=" + redis.getMappedPort(TestServices.REDIS_PORT),
                        "milau.storage.redis.key-prefix=" + TestServices.uniqueName("starter"))
                .run(context -> {
                    assertThat(context).hasSingleBean(RedisJobStorage.class)
                            .hasSingleBean(MilauRedisClient.class)
                            .doesNotHaveBean(UnifiedJedis.class);
                    assertGreets(context.getBean(JobClient.class), context.getBean(GreetHandler.class));
                });
    }

    @Test
    void readsAJedisConnectionFactory() {
        runner.withUserConfiguration(JedisFactoryConfig.class)
                .withPropertyValues("milau.storage.redis.key-prefix=" + TestServices.uniqueName("starter"))
                .run(context -> {
                    assertThat(context).hasSingleBean(MilauRedisClient.class);
                    assertGreets(context.getBean(JobClient.class), context.getBean(GreetHandler.class));
                });
    }

    @Test
    void refusesASentinelConnectionFactory() {
        runner.withUserConfiguration(SentinelFactoryConfig.class).run(context -> assertThat(context)
                .getFailure()
                .rootCause()
                .hasMessageContaining("talks to Redis Sentinel, which Milau does not translate"));
    }

    private static void assertGreets(JobClient client, GreetHandler handler) throws InterruptedException {
        client.enqueue(new Greet("ada"));
        assertThat(handler.greeted.poll(20, TimeUnit.SECONDS)).isEqualTo("ada");
    }

    @Configuration(proxyBeanMethods = false)
    static class GreetConfig {
        @Bean
        GreetHandler greetHandler() {
            return new GreetHandler();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class RedisClientConfig {
        @Bean(destroyMethod = "close")
        UnifiedJedis redisClient() {
            GenericContainer<?> redis = TestServices.redis();
            return RedisClient.create(redis.getHost(), redis.getMappedPort(TestServices.REDIS_PORT));
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class JedisFactoryConfig {
        @Bean
        JedisConnectionFactory redisConnectionFactory() {
            GenericContainer<?> redis = TestServices.redis();
            return new JedisConnectionFactory(
                    new RedisStandaloneConfiguration(redis.getHost(), redis.getMappedPort(TestServices.REDIS_PORT)));
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class SentinelFactoryConfig {
        @Bean
        LettuceConnectionFactory redisConnectionFactory() {
            var sentinel = new RedisSentinelConfiguration().master("mymaster").sentinel("localhost", 26379);
            return new LettuceConnectionFactory(sentinel);
        }
    }
}
