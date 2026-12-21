package io.github.kigsmtua.milau.spring.boot;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kigsmtua.milau.spring.boot.actuate.MilauHealthAutoConfiguration;
import io.github.kigsmtua.milau.spring.boot.actuate.MilauMetricsAutoConfiguration;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.annotation.ImportCandidates;

class MilauAutoConfigurationRegistrationTest {

    @Test
    void theAutoConfigurationsAreRegistered() {
        var candidates = ImportCandidates.load(AutoConfiguration.class, getClass().getClassLoader());

        assertThat(candidates.getCandidates()).contains(
                MilauAutoConfiguration.class.getName(),
                MilauHealthAutoConfiguration.class.getName(),
                MilauMetricsAutoConfiguration.class.getName());
    }

    @Test
    void thePropertiesHaveMetadata() throws IOException {
        try (InputStream metadata = getClass().getResourceAsStream("/META-INF/spring-configuration-metadata.json")) {
            assertThat(metadata).isNotNull();
            String json = new String(metadata.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(json).contains(
                    "\"milau.storage.type\"",
                    "\"milau.background-job-server.enabled\"",
                    "\"milau.metrics.refresh-interval\"",
                    "\"management.health.milau.enabled\"");
        }
    }
}
