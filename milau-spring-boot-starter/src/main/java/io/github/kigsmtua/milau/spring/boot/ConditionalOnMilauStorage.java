package io.github.kigsmtua.milau.spring.boot;

import io.github.kigsmtua.milau.spring.boot.MilauProperties.StorageType;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionMessage;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.ConfigurationCondition;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.ClassUtils;

/**
 * Matches when {@code milau.storage.type} selects the storage provider {@link #value()}: when the
 * property names it, or when it is {@code auto} and what that provider needs is there. Storage
 * configurations are imported in order of preference, each only if no JobStorage bean exists yet.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Conditional(ConditionalOnMilauStorage.OnMilauStorageCondition.class)
@interface ConditionalOnMilauStorage {

    /**
     * Returns the storage provider the annotated configuration creates.
     *
     * @return the storage type, never {@link StorageType#AUTO}
     */
    StorageType value();

    /** Evaluates {@link ConditionalOnMilauStorage}. */
    final class OnMilauStorageCondition extends SpringBootCondition implements ConfigurationCondition {

        static final String PROPERTY = "milau.storage.type";

        /** The bean types, by name, whose beans make {@code auto} choose each provider. */
        private static final Map<StorageType, String[]> AUTO_CANDIDATES = Map.of(
                StorageType.POSTGRES, new String[] {"javax.sql.DataSource"},
                StorageType.REDIS, new String[] {
                    "redis.clients.jedis.UnifiedJedis",
                    "org.springframework.data.redis.connection.RedisConnectionFactory"},
                StorageType.MEMORY, new String[0]);

        @Override
        public ConfigurationPhase getConfigurationPhase() {
            // The bean definitions auto mode looks for exist only once the beans are registered.
            return ConfigurationPhase.REGISTER_BEAN;
        }

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            Map<String, Object> attributes = Objects.requireNonNull(
                    metadata.getAnnotationAttributes(ConditionalOnMilauStorage.class.getName()));
            StorageType provider = (StorageType) attributes.get("value");
            StorageType configured = configuredType(context);
            var message = ConditionMessage.forCondition(ConditionalOnMilauStorage.class, provider);
            if (configured == provider) {
                return ConditionOutcome.match(message.because(PROPERTY + " is " + configured));
            }
            if (configured != StorageType.AUTO) {
                return ConditionOutcome.noMatch(message.because(PROPERTY + " is " + configured));
            }
            String[] candidates = AUTO_CANDIDATES.get(provider);
            if (candidates.length == 0) {
                return ConditionOutcome.match(message.because(PROPERTY + " is auto"));
            }
            ConfigurableListableBeanFactory beanFactory = context.getBeanFactory();
            for (String candidate : candidates) {
                if (beanFactory != null && ClassUtils.isPresent(candidate, context.getClassLoader())) {
                    Class<?> type = ClassUtils.resolveClassName(candidate, context.getClassLoader());
                    if (beanFactory.getBeanNamesForType(type, true, false).length > 0) {
                        return ConditionOutcome.match(message.because(PROPERTY + " is auto and there is a "
                                + type.getSimpleName() + " bean"));
                    }
                }
            }
            return ConditionOutcome.noMatch(message.because(PROPERTY + " is auto and there is no bean of type "
                    + String.join(" or ", candidates)));
        }

        static StorageType configuredType(ConditionContext context) {
            return Binder.get(context.getEnvironment()).bind(PROPERTY, StorageType.class).orElse(StorageType.AUTO);
        }
    }
}
