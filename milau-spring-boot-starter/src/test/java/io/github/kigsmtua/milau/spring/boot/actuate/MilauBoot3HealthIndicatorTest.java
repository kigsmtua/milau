package io.github.kigsmtua.milau.spring.boot.actuate;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kigsmtua.milau.core.server.BackgroundJobServer;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import io.github.kigsmtua.milau.spring.boot.MilauAutoConfiguration;
import io.github.kigsmtua.milau.testing.server.FaultyJobStorage;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Tag("boot3")
class MilauBoot3HealthIndicatorTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(MilauAutoConfiguration.class, MilauHealthAutoConfiguration.class));

    @Test
    void isUpWhileStorageAnswersAndDescribesTheServer() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(MilauBoot3HealthIndicator.class).hasBean("milauHealthIndicator");
            BackgroundJobServer server = context.getBean(BackgroundJobServer.class);

            Health health = context.getBean(MilauBoot3HealthIndicator.class).health();

            assertThat(health.getStatus()).isEqualTo(Status.UP);
            assertThat(health.getDetails())
                    .containsEntry("storage", "InMemoryJobStorage")
                    .containsEntry("server", server.info().id())
                    .containsEntry("servers", 1)
                    .containsKeys("master", "runningJobs");
        });
    }

    @Test
    void isDownWhenStorageDoesNotAnswer() {
        runner.withUserConfiguration(FaultyStorageConfig.class).run(context -> {
            context.getBean(FaultyJobStorage.class).down();

            Health health = context.getBean(MilauBoot3HealthIndicator.class).health();

            assertThat(health.getStatus()).isEqualTo(Status.DOWN);
            assertThat(health.getDetails()).containsKey("error").containsEntry("storage", "FaultyJobStorage");
        });
    }

    @Test
    void describesOnlyStorageWhenTheApplicationRunsNoServer() {
        runner.withPropertyValues("milau.background-job-server.enabled=false").run(context -> {
            Health health = context.getBean(MilauBoot3HealthIndicator.class).health();

            assertThat(health.getStatus()).isEqualTo(Status.UP);
            assertThat(health.getDetails()).containsOnlyKeys("storage", "servers");
        });
    }

    @Test
    void canBeTurnedOff() {
        runner.withPropertyValues("management.health.milau.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean("milauHealthIndicator"));
        runner.withPropertyValues("management.health.defaults.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean("milauHealthIndicator"));
        runner.withPropertyValues("management.health.defaults.enabled=false", "management.health.milau.enabled=true")
                .run(context -> assertThat(context).hasBean("milauHealthIndicator"));
    }

    @Configuration(proxyBeanMethods = false)
    static class FaultyStorageConfig {
        @Bean
        FaultyJobStorage faultyStorage() {
            return new FaultyJobStorage(new InMemoryJobStorage());
        }
    }
}
