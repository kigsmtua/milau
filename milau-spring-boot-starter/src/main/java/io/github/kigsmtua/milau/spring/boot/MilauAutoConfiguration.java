package io.github.kigsmtua.milau.spring.boot;

import io.github.kigsmtua.milau.core.client.JobClient;
import io.github.kigsmtua.milau.core.client.JobClientFilter;
import io.github.kigsmtua.milau.core.client.JobHandlerRegistry;
import io.github.kigsmtua.milau.core.client.RecurringJobClient;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import io.github.kigsmtua.milau.core.lambda.JobActivator;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.RecurringJobStorage;
import java.time.Clock;
import java.util.function.UnaryOperator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * Milau auto-configuration, for Spring Boot 3.5 and 4.
 *
 * <ul>
 *   <li><b>Storage.</b> A {@link JobStorage} bean, unless the application defines one, chosen by
 *       {@code milau.storage.type}: with {@code auto}, the default, PostgreSQL if
 *       {@code milau-storage-postgres} is on the classpath and there is a DataSource, else Redis if
 *       {@code milau-storage-redis} is on the classpath and there is a Jedis {@code UnifiedJedis} or a
 *       Spring Data Redis connection factory, else in memory, with a warning.
 *   <li><b>Clients.</b> A {@link JobClient}, with the {@link JobClientFilter} beans, and a
 *       {@link RecurringJobClient}.
 *   <li><b>Server.</b> A {@link io.github.kigsmtua.milau.core.server.BackgroundJobServer}, unless
 *       {@code milau.background-job-server.enabled} is false. It runs every
 *       {@link io.github.kigsmtua.milau.core.client.JobHandler} bean, calls lambda jobs on beans through
 *       a {@link SpringJobActivator}, registers the recurring jobs that bean classes and methods
 *       declare with {@link io.github.kigsmtua.milau.core.client.Recurring}, and applies the
 *       {@link io.github.kigsmtua.milau.core.server.JobFilter} beans. It starts once the context is
 *       refreshed and shuts down gracefully when the context closes.
 * </ul>
 *
 * <p>Every bean backs off when the application defines its own of the same type.
 */
@AutoConfiguration(afterName = {
    "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
    "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration",
    "org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration",
    "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration"})
@EnableConfigurationProperties(MilauProperties.class)
@Import({
    MilauStorageConfiguration.Postgres.class,
    MilauStorageConfiguration.Redis.class,
    MilauStorageConfiguration.InMemory.class,
    MilauStorageConfiguration.Unavailable.class,
    MilauServerConfiguration.class})
public final class MilauAutoConfiguration {

    static final String STORAGE_METRICS = "milauStorageMetrics";

    /** Creates the auto-configuration; Spring calls this. */
    public MilauAutoConfiguration() {
    }

    /**
     * Writes and reads job args, and storage's JSON columns.
     *
     * @return Milau's default mapper
     */
    @Bean
    @ConditionalOnMissingBean
    public JsonMapper milauJsonMapper() {
        return new JacksonJsonMapper();
    }

    /**
     * Creates jobs.
     *
     * @param storage where jobs are stored
     * @param jsonMapper writes args
     * @param storageMetrics measures the storage, when metrics are on
     * @param filters change the options of the jobs the client creates
     * @return the client
     */
    @Bean
    @ConditionalOnMissingBean
    public JobClient jobClient(JobStorage storage, JsonMapper jsonMapper,
            @Qualifier(STORAGE_METRICS) ObjectProvider<UnaryOperator<JobStorage>> storageMetrics,
            ObjectProvider<JobClientFilter> filters) {
        JobStorage measured = storageMetrics.getIfAvailable(UnaryOperator::identity).apply(storage);
        JobClient client = new JobClient(measured, jsonMapper, Clock.systemUTC());
        for (JobClientFilter filter : filters.orderedStream().toList()) {
            client = client.withFilter(filter);
        }
        return client;
    }

    /**
     * Creates, triggers and deletes recurring jobs.
     *
     * @param storage where recurring jobs are stored
     * @param jsonMapper writes args
     * @param storageMetrics measures the storage, when metrics are on
     * @return the client
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(RecurringJobStorage.class)
    public RecurringJobClient recurringJobClient(RecurringJobStorage storage, JsonMapper jsonMapper,
            @Qualifier(STORAGE_METRICS) ObjectProvider<UnaryOperator<JobStorage>> storageMetrics) {
        JobStorage measured = storageMetrics.getIfAvailable(UnaryOperator::identity).apply(storage);
        return new RecurringJobClient((RecurringJobStorage) measured, jsonMapper, Clock.systemUTC());
    }

    /**
     * Supplies the beans lambda jobs call their methods on.
     *
     * @param beanFactory where beans are looked up
     * @return a {@link SpringJobActivator}
     */
    @Bean
    @ConditionalOnMissingBean
    public JobActivator milauJobActivator(ConfigurableListableBeanFactory beanFactory) {
        return new SpringJobActivator(beanFactory);
    }

    /**
     * Maps job types to the JobHandler beans that run them.
     *
     * @param beanFactory where the JobHandler beans are found
     * @return a registry of every JobHandler bean
     */
    @Bean
    @ConditionalOnMissingBean
    public JobHandlerRegistry milauJobHandlerRegistry(ConfigurableListableBeanFactory beanFactory) {
        return JobHandlerBeans.registry(beanFactory);
    }
}
