package io.github.kigsmtua.milau.core.storage;

import io.github.kigsmtua.milau.core.job.JobConstraints;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/**
 * Describes a running background job server, as it announces itself to storage on every heartbeat.
 *
 * @param id the server's unique id; it is also the owner of every lease the server holds
 * @param name a human-readable name, such as the host and process id
 * @param queues the queues the server claims from, without duplicates
 * @param workerCount how many jobs the server runs at once
 */
public record ServerInfo(String id, String name, List<String> queues, int workerCount) {

    /** Validates every field. */
    public ServerInfo {
        JobConstraints.requireOwner(id);
        JobConstraints.requireName(name);
        Objects.requireNonNull(queues, "queues");
        var unique = new LinkedHashSet<String>();
        for (String queue : queues) {
            unique.add(JobConstraints.requireQueue(queue));
        }
        if (unique.isEmpty()) {
            throw new IllegalArgumentException("a server claims from at least one queue");
        }
        queues = List.copyOf(unique);
        if (workerCount < 1) {
            throw new IllegalArgumentException("workerCount must be at least 1, got " + workerCount);
        }
    }
}
