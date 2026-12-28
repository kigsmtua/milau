package io.github.kigsmtua.milau.spring.boot;

import io.github.kigsmtua.milau.core.client.JobHandlerRegistry;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import io.github.kigsmtua.milau.core.lambda.JobActivator;
import io.github.kigsmtua.milau.core.server.BackgroundJobServer;
import io.github.kigsmtua.milau.core.server.JobFilter;
import io.github.kigsmtua.milau.core.server.RetryFilter;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The background job server: built from the {@code milau.background-job-server.*} properties, the
 * JobHandler, JobFilter and RetryFilter beans and the recurring jobs beans declare, started once the
 * application context is refreshed and shut down gracefully when it closes.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "milau.background-job-server.enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnMissingBean(BackgroundJobServer.class)
class MilauServerConfiguration {

    @Bean(destroyMethod = "close")
    BackgroundJobServer milauBackgroundJobServer(JobStorage storage, JobHandlerRegistry handlers,
            JobActivator jobActivator, JsonMapper jsonMapper, ObjectProvider<JobFilter> filters,
            @Qualifier(MilauAutoConfiguration.STORAGE_METRICS) ObjectProvider<UnaryOperator<JobStorage>>
                    storageMetrics,
            MilauProperties properties) {
        MilauProperties.Server settings = properties.getBackgroundJobServer();
        JobStorage measured = storageMetrics.getIfAvailable(UnaryOperator::identity).apply(storage);
        BackgroundJobServer.Builder builder = BackgroundJobServer.builder(measured, handlers)
                .queues(settings.getQueues())
                .jobActivator(jobActivator)
                .jsonMapper(jsonMapper);
        set(settings.getName(), builder::name);
        set(settings.getWorkerCount(), builder::workerCount);
        set(settings.getPollInterval(), builder::pollInterval);
        set(settings.getLeaseDuration(), builder::leaseDuration);
        set(settings.getHeartbeatInterval(), builder::heartbeatInterval);
        set(settings.getServerTimeout(), builder::serverTimeout);
        set(settings.getShutdownTimeout(), builder::shutdownTimeout);
        set(settings.getSucceededRetention(), builder::succeededRetention);
        set(settings.getDeletedRetention(), builder::deletedRetention);
        set(settings.getMissedRunThreshold(), builder::missedRunThreshold);
        RetryFilter retryFilter = null;
        for (JobFilter filter : filters.orderedStream().toList()) {
            if (filter instanceof RetryFilter retry) {
                if (retryFilter != null) {
                    throw new IllegalStateException("there are two RetryFilter beans; Milau's server uses one");
                }
                retryFilter = retry;
                builder.retryFilter(retry);
            } else {
                builder.filter(filter);
            }
        }
        return builder.build();
    }

    @Bean
    MilauServerLifecycle milauServerLifecycle(BackgroundJobServer milauBackgroundJobServer,
            JobHandlerRegistry handlers, JsonMapper jsonMapper, ConfigurableListableBeanFactory beanFactory) {
        return new MilauServerLifecycle(milauBackgroundJobServer,
                () -> RecurringBeans.find(beanFactory, handlers, jsonMapper));
    }

    private static <T> void set(T value, Consumer<T> setter) {
        if (value != null) {
            setter.accept(value);
        }
    }
}
