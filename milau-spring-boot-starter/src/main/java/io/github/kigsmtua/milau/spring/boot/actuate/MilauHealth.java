package io.github.kigsmtua.milau.spring.boot.actuate;

import io.github.kigsmtua.milau.core.server.BackgroundJobServer;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.ObjectProvider;

/**
 * Milau's health, apart from any Spring Boot health API so that the Spring Boot 3 and 4 indicators
 * share it. Milau is up when storage answers: the check reads the servers registered in storage.
 * The details name the storage, count the servers and, when this application runs a server, give its
 * id, whether it is the master and how many jobs it runs.
 */
final class MilauHealth {

    /** The outcome of one check. */
    record Report(Map<String, Object> details, RuntimeException error) {

        boolean up() {
            return error == null;
        }
    }

    private final JobStorage storage;
    private final ObjectProvider<BackgroundJobServer> server;

    MilauHealth(JobStorage storage, ObjectProvider<BackgroundJobServer> server) {
        this.storage = Objects.requireNonNull(storage, "storage");
        this.server = Objects.requireNonNull(server, "server");
    }

    Report check() {
        var details = new LinkedHashMap<String, Object>();
        details.put("storage", storage.getClass().getSimpleName());
        BackgroundJobServer local = server.getIfAvailable();
        if (local != null) {
            details.put("server", local.info().id());
            details.put("master", local.isMaster());
            details.put("runningJobs", local.runningJobCount());
        }
        try {
            details.put("servers", storage.findServers().size());
            return new Report(details, null);
        } catch (RuntimeException e) {
            return new Report(details, e);
        }
    }
}
