package io.github.kigsmtua.milau.testing;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MilauTestFixturesSmokeTest {

    @Test
    void moduleIsOnTheClasspath() {
        assertThat(MilauTestFixtures.ARTIFACT_ID).isEqualTo("milau-test-fixtures");
    }
}
