package io.github.kigsmtua.milau.spring.boot;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import io.github.kigsmtua.milau.core.client.JobClient;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.spring.boot.TestBeans.Greet;
import io.github.kigsmtua.milau.spring.boot.TestBeans.GreetHandler;
import io.github.kigsmtua.milau.storage.postgres.PostgresJobStorage;
import io.github.kigsmtua.milau.storage.redis.RedisJobStorage;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.testcontainers.postgresql.PostgreSQLContainer;
import redis.clients.jedis.RedisClient;
import redis.clients.jedis.UnifiedJedis;

class PostgresStorageAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(MilauAutoConfiguration.class))
            .withPropertyValues("milau.background-job-server.poll-interval=50ms");

    @Test
    void choosesPostgresWhenThereIsADataSourceAndRunsJobsOnIt() {
        String schema = TestServices.uniqueName("starter");
        runner.withUserConfiguration(DataSourceConfig.class, GreetConfig.class)
                .withPropertyValues("milau.storage.postgres.schema=" + schema)
                .run(context -> {
                    assertThat(context).hasSingleBean(PostgresJobStorage.class);
                    assertThat(context.getBean(PostgresJobStorage.class).schema()).isEqualTo(schema);

                    context.getBean(JobClient.class).enqueue(new Greet("ada"));

                    assertThat(context.getBean(GreetHandler.class).greeted.poll(20, TimeUnit.SECONDS))
                            .isEqualTo("ada");
                });
    }

    @Test
    void comesAfterSpringBootsDataSourceAutoConfiguration() {
        PostgreSQLContainer postgres = TestServices.postgres();
        runner.withConfiguration(AutoConfigurationClasses.dataSource())
                .withPropertyValues(
                        "spring.datasource.url=" + postgres.getJdbcUrl(),
                        "spring.datasource.username=" + postgres.getUsername(),
                        "spring.datasource.password=" + postgres.getPassword(),
                        "milau.storage.postgres.schema=" + TestServices.uniqueName("starter"))
                .run(context -> assertThat(context).hasSingleBean(PostgresJobStorage.class));
    }

    @Test
    void prefersPostgresToRedisWhenBothAreThere() {
        runner.withUserConfiguration(DataSourceConfig.class, RedisClientConfig.class)
                .withPropertyValues("milau.storage.postgres.schema=" + TestServices.uniqueName("starter"))
                .run(context -> assertThat(context.getBean(JobStorage.class)).isInstanceOf(PostgresJobStorage.class));
    }

    @Test
    void theStorageTypePropertyOverridesThePreference() {
        runner.withUserConfiguration(DataSourceConfig.class, RedisClientConfig.class)
                .withPropertyValues(
                        "milau.storage.type=redis",
                        "milau.storage.redis.key-prefix=" + TestServices.uniqueName("starter"))
                .run(context -> assertThat(context.getBean(JobStorage.class)).isInstanceOf(RedisJobStorage.class));
    }

    @Test
    void withoutMigrationsStartupChecksTheSchemaIsUpToDate() {
        runner.withUserConfiguration(DataSourceConfig.class)
                .withPropertyValues(
                        "milau.storage.postgres.schema=" + TestServices.uniqueName("starter"),
                        "milau.storage.postgres.apply-migrations=false")
                .run(context -> assertThat(context).hasFailed());
    }

    @Configuration(proxyBeanMethods = false)
    static class DataSourceConfig {
        @Bean(destroyMethod = "close")
        HikariDataSource dataSource() {
            return TestServices.dataSource();
        }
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
            var redis = TestServices.redis();
            return RedisClient.create(redis.getHost(), redis.getMappedPort(TestServices.REDIS_PORT));
        }
    }

}
