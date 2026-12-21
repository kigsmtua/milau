package io.github.kigsmtua.milau.spring.boot.actuate;

import io.github.kigsmtua.milau.core.server.BackgroundJobServer;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.spring.boot.MilauAutoConfiguration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Milau's health indicator, {@code milau}, on Spring Boot 4 ({@code spring-boot-health}) or Spring
 * Boot 3 ({@code spring-boot-actuator}). Turn it off with {@code management.health.milau.enabled=false}.
 */
@AutoConfiguration(after = MilauAutoConfiguration.class)
@ConditionalOnBean(JobStorage.class)
@Conditional(MilauHealthAutoConfiguration.OnMilauHealthEnabled.class)
public final class MilauHealthAutoConfiguration {

    static final String BOOT4_HEALTH_INDICATOR = "org.springframework.boot.health.contributor.HealthIndicator";
    static final String BOOT3_HEALTH_INDICATOR = "org.springframework.boot.actuate.health.HealthIndicator";

    /** Creates the auto-configuration; Spring calls this. */
    public MilauHealthAutoConfiguration() {
    }

    /** The indicator for Spring Boot 4. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = BOOT4_HEALTH_INDICATOR)
    static class Boot4 {

        @Bean
        @ConditionalOnMissingBean(name = "milauHealthIndicator")
        MilauHealthIndicator milauHealthIndicator(JobStorage storage, ObjectProvider<BackgroundJobServer> server) {
            return new MilauHealthIndicator(storage, server);
        }
    }

    /** The indicator for Spring Boot 3. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = BOOT3_HEALTH_INDICATOR)
    @ConditionalOnMissingClass(BOOT4_HEALTH_INDICATOR)
    static class Boot3 {

        @Bean
        @ConditionalOnMissingBean(name = "milauHealthIndicator")
        MilauBoot3HealthIndicator milauHealthIndicator(JobStorage storage,
                ObjectProvider<BackgroundJobServer> server) {
            return new MilauBoot3HealthIndicator(storage, server);
        }
    }

    /**
     * Matches unless {@code management.health.milau.enabled}, or else
     * {@code management.health.defaults.enabled}, is false: what Spring Boot's own health indicators
     * do, on both lines.
     */
    static final class OnMilauHealthEnabled extends SpringBootCondition {

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            var environment = context.getEnvironment();
            Boolean milau = environment.getProperty("management.health.milau.enabled", Boolean.class);
            if (milau != null) {
                return milau
                        ? ConditionOutcome.match("management.health.milau.enabled is true")
                        : ConditionOutcome.noMatch("management.health.milau.enabled is false");
            }
            boolean defaults = environment.getProperty("management.health.defaults.enabled", Boolean.class, true);
            return defaults
                    ? ConditionOutcome.match("management.health.defaults.enabled is true")
                    : ConditionOutcome.noMatch("management.health.defaults.enabled is false");
        }
    }
}
