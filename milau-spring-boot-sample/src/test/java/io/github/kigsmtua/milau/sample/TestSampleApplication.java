package io.github.kigsmtua.milau.sample;

import org.springframework.boot.SpringApplication;

/**
 * Runs the sample on a PostgreSQL in a container, with no database to install:
 * {@code ./gradlew :milau-spring-boot-sample:bootTestRun}.
 */
final class TestSampleApplication {

    private TestSampleApplication() {
    }

    public static void main(String[] args) {
        SpringApplication.from(SampleApplication::main).with(TestcontainersConfiguration.class).run(args);
    }
}
