package io.github.kigsmtua.milau.dashboard.api;

import io.github.kigsmtua.milau.core.storage.ServerStatus;
import java.util.List;

/**
 * A background job server, as storage last heard from it.
 *
 * @param id the server's id, which is also the owner of the leases it holds
 * @param name its human-readable name
 * @param queues the queues it claims from
 * @param workerCount how many jobs it runs at once
 * @param firstHeartbeatAt when storage first heard from it, as an ISO-8601 instant
 * @param lastHeartbeatAt when storage last heard from it, as an ISO-8601 instant
 */
public record ServerView(
        String id, String name, List<String> queues, int workerCount, String firstHeartbeatAt,
        String lastHeartbeatAt) {

    static ServerView of(ServerStatus status) {
        return new ServerView(
                status.id(),
                status.server().name(),
                status.server().queues(),
                status.server().workerCount(),
                status.firstHeartbeatAt().toString(),
                status.lastHeartbeatAt().toString());
    }
}
