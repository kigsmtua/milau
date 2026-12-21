package io.github.kigsmtua.milau.spring.boot;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kigsmtua.milau.spring.boot.actuate.MilauHealthAutoConfiguration;
import io.github.kigsmtua.milau.spring.boot.actuate.MilauMetricsAutoConfiguration;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.annotation.ImportCandidates;
import tools.jackson.databind.json.JsonMapper;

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
        Map<String, Map<?, ?>> properties = new HashMap<>();
        try (InputStream metadata = getClass().getResourceAsStream("/META-INF/spring-configuration-metadata.json")) {
            assertThat(metadata).isNotNull();
            Map<?, ?> json = JsonMapper.builder().build().readValue(metadata, Map.class);
            for (Object property : (List<?>) json.get("properties")) {
                Map<?, ?> fields = (Map<?, ?>) property;
                properties.put((String) fields.get("name"), fields);
            }
        }

        assertThat(properties).containsKeys(
                "milau.storage.type",
                "milau.background-job-server.enabled",
                "milau.background-job-server.queues",
                "milau.metrics.refresh-interval",
                "management.health.milau.enabled");
        assertThat(properties.get("milau.background-job-server.queues").get("defaultValue"))
                .isEqualTo(List.of("default"));
        assertThat(properties.get("management.health.milau.enabled").get("defaultValue")).isEqualTo(true);
        assertThat(properties.get("management.health.milau.enabled").get("type")).isEqualTo("java.lang.Boolean");
    }
}
