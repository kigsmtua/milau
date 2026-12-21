package io.github.kigsmtua.milau.spring.boot;

import java.util.Arrays;
import java.util.Objects;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.util.ClassUtils;

/**
 * Spring Boot's own auto-configurations that moved between Spring Boot 3 and 4, looked up by name so
 * the same tests run on both lines.
 */
final class AutoConfigurationClasses {

    private AutoConfigurationClasses() {
    }

    static AutoConfigurations dataSource() {
        return AutoConfigurations.of(first(
                "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
                "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration"));
    }

    static AutoConfigurations redis() {
        return AutoConfigurations.of(first(
                "org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration",
                "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration"));
    }

    private static Class<?> first(String... names) {
        ClassLoader loader = AutoConfigurationClasses.class.getClassLoader();
        return Arrays.stream(names)
                .filter(name -> ClassUtils.isPresent(name, loader))
                .map(name -> ClassUtils.resolveClassName(name, loader))
                .filter(Objects::nonNull)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("none of " + Arrays.toString(names) + " is present"));
    }
}
