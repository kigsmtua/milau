package io.github.kigsmtua.milau.core.storage;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/**
 * A server as storage last heard from it.
 *
 * @param server what the server announced in its latest heartbeat
 * @param firstHeartbeatAt when storage first heard from the server
 * @param lastHeartbeatAt when storage last heard from the server
 */
public record ServerStatus(ServerInfo server, Instant firstHeartbeatAt, Instant lastHeartbeatAt) {

    /** Requires every field and keeps the times to the microsecond. */
    public ServerStatus {
        Objects.requireNonNull(server, "server");
        firstHeartbeatAt = Objects.requireNonNull(firstHeartbeatAt, "firstHeartbeatAt")
                .truncatedTo(ChronoUnit.MICROS);
        lastHeartbeatAt = Objects.requireNonNull(lastHeartbeatAt, "lastHeartbeatAt")
                .truncatedTo(ChronoUnit.MICROS);
        if (lastHeartbeatAt.isBefore(firstHeartbeatAt)) {
            throw new IllegalArgumentException("lastHeartbeatAt " + lastHeartbeatAt
                    + " is before firstHeartbeatAt " + firstHeartbeatAt);
        }
    }

    /**
     * Returns the server's id.
     *
     * @return the id
     */
    public String id() {
        return server.id();
    }
}
