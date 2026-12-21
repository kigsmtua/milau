package io.github.kigsmtua.milau.spring.boot.actuate;

import io.github.kigsmtua.milau.core.server.BackgroundJobServer;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.spring.boot.MilauAutoConfiguration;
import io.github.kigsmtua.milau.spring.boot.MilauProperties;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/**
 * Milau's Micrometer metrics, {@link MilauMetrics}, when Micrometer is on the classpath. Spring Boot
 * binds them to its meter registries. Turn them off with {@code milau.metrics.enabled=false}.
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
     * Creates Milau's metrics.
     *
     * @param storage where jobs and servers are counted
     * @param server this application's background job server, if it runs one
     * @param properties the {@code milau.metrics.*} settings
     * @return the metrics
     */
    @Bean
    @ConditionalOnMissingBean
    public MilauMetrics milauMetrics(JobStorage storage, ObjectProvider<BackgroundJobServer> server,
            MilauProperties properties) {
        return new MilauMetrics(storage, server::getIfAvailable, properties.getMetrics().getRefreshInterval());
    }
}
