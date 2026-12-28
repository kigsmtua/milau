package io.github.kigsmtua.milau.spring.boot.actuate;

import io.github.kigsmtua.milau.core.server.BackgroundJobServer;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.micrometer.MilauMetrics;
import io.github.kigsmtua.milau.spring.boot.JobStorageDecorator;
import io.github.kigsmtua.milau.spring.boot.MilauAutoConfiguration;
import io.github.kigsmtua.milau.spring.boot.MilauProperties;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

/**
 * Milau's Micrometer metrics, {@link MilauMetrics}, when Micrometer is on the classpath. Spring Boot
 * binds them to its meter registries. They measure the application's server and the storage calls of
 * the auto-configured clients and server. Turn them off with {@code milau.metrics.enabled=false}.
 */
@AutoConfiguration(after = MilauAutoConfiguration.class)
@ConditionalOnClass(MeterBinder.class)
@ConditionalOnBean(JobStorage.class)
@ConditionalOnProperty(name = "milau.metrics.enabled", havingValue = "true", matchIfMissing = true)
public final class MilauMetricsAutoConfiguration {

    /** Creates the auto-configuration; Spring calls this. */
    public MilauMetricsAutoConfiguration() {
    }

    /**
     * Creates Milau's metrics. As a job filter they run first, so the processing timer covers the
     * other filters.
     *
     * @param storage where jobs and servers are counted
     * @param properties the {@code milau.metrics.*} settings
     * @return the metrics
     */
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    @ConditionalOnMissingBean
    public MilauMetrics milauMetrics(JobStorage storage, MilauProperties properties) {
        return new MilauMetrics(storage, properties.getMetrics().getRefreshInterval());
    }

    @Bean
    JobStorageDecorator milauStorageMetrics(MilauMetrics metrics) {
        return metrics::instrument;
    }

    /** Runs once the server exists: the server needs the metrics first, as one of its filters. */
    @Bean
    SmartInitializingSingleton milauServerMetrics(MilauMetrics metrics, ObjectProvider<BackgroundJobServer> server) {
        return () -> server.ifAvailable(metrics::monitor);
    }
}
