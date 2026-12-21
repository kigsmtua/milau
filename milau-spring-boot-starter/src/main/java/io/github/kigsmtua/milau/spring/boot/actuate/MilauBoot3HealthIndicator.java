package io.github.kigsmtua.milau.spring.boot.actuate;

import io.github.kigsmtua.milau.core.server.BackgroundJobServer;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

/**
 * Milau's health indicator on Spring Boot 3, shown as {@code milau} under the health endpoint. It is
 * up when storage answers; its details name the storage, count the background job servers and
 * describe this application's server, if it runs one.
 */
public final class MilauBoot3HealthIndicator implements HealthIndicator {

    private final MilauHealth health;

    /**
     * Creates the indicator.
     *
     * @param storage the storage to check
     * @param server this application's background job server, if it runs one
     */
    public MilauBoot3HealthIndicator(JobStorage storage, ObjectProvider<BackgroundJobServer> server) {
        this.health = new MilauHealth(storage, server);
    }

    @Override
    public Health health() {
        MilauHealth.Report report = health.check();
        Health.Builder builder = report.up() ? Health.up() : Health.down().withException(report.error());
        return builder.withDetails(report.details()).build();
    }
}
