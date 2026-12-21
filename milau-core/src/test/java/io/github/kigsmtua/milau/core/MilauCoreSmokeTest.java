package io.github.kigsmtua.milau.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

class MilauCoreSmokeTest {

    @Test
    void moduleIsOnTheClasspath() {
        assertThat(MilauCore.ARTIFACT_ID).isEqualTo("milau-core");
    }

    @Test
    void runtimeProvidesVirtualThreads() throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var ranOnVirtualThread = executor.submit(() -> Thread.currentThread().isVirtual());
            assertThat(ranOnVirtualThread.get()).isTrue();
        }
    }
}
