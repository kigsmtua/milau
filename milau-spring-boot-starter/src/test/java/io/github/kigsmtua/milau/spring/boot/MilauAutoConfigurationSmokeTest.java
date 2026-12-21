package io.github.kigsmtua.milau.spring.boot;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.annotation.ImportCandidates;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class MilauAutoConfigurationSmokeTest {

    @Test
    void autoConfigurationIsRegistered() {
        var candidates = ImportCandidates.load(AutoConfiguration.class, getClass().getClassLoader());
        assertThat(candidates.getCandidates()).contains(MilauAutoConfiguration.class.getName());
    }

    @Test
    void contextStartsWithTheAutoConfiguration() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(MilauAutoConfiguration.class))
                .run(context -> assertThat(context).hasNotFailed());
    }
}
