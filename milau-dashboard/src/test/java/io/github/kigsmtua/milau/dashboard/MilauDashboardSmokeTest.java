package io.github.kigsmtua.milau.dashboard;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MilauDashboardSmokeTest {

    @Test
    void moduleIsOnTheClasspath() {
        assertThat(MilauDashboard.ARTIFACT_ID).isEqualTo("milau-dashboard");
    }
}
