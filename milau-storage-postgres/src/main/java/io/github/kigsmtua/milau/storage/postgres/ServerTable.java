package io.github.kigsmtua.milau.storage.postgres;

import io.github.kigsmtua.milau.core.storage.JobStorageException;
import io.github.kigsmtua.milau.core.storage.ServerInfo;
import io.github.kigsmtua.milau.core.storage.ServerStatus;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The SQL behind the server registry and the master lease: the {@code milau_servers} and
 * {@code milau_master} tables. Every statement is atomic on its own.
 */
final class ServerTable {

    private static final String SERVER_COLUMNS =
            "id, name, queues, worker_count, first_heartbeat_at, last_heartbeat_at";

    private final Clock clock;
    private final String upsert;
    private final String selectAll;
    private final String delete;
    private final String deleteSilent;
    private final String acquireMaster;
    private final String releaseMaster;

    ServerTable(String quotedSchema, Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
        String servers = quotedSchema + ".milau_servers";
        String master = quotedSchema + ".milau_master";
        upsert = "insert into " + servers + " as s (" + SERVER_COLUMNS + ") values (?, ?, ?, ?, ?, ?) "
                + "on conflict (id) do update set name = excluded.name, queues = excluded.queues, "
                + "worker_count = excluded.worker_count, "
                + "last_heartbeat_at = greatest(s.first_heartbeat_at, excluded.last_heartbeat_at) "
                + "returning " + SERVER_COLUMNS;
        selectAll = "select " + SERVER_COLUMNS + " from " + servers + " order by first_heartbeat_at, id";
        delete = "delete from " + servers + " where id = ?";
        deleteSilent = "delete from " + servers + " where last_heartbeat_at <= ?";
        // One statement, so concurrent servers see one outcome: the row is taken over only when it
        // is free, its own or expired, and RETURNING says whether this server holds it.
        acquireMaster = "insert into " + master + " as m (singleton, owner, expires_at) values (true, ?, ?) "
                + "on conflict (singleton) do update set owner = excluded.owner, expires_at = excluded.expires_at "
                + "where m.owner = excluded.owner or m.expires_at <= ? "
                + "returning owner";
        releaseMaster = "delete from " + master + " where owner = ?";
    }

    ServerStatus heartbeat(Connection connection, ServerInfo server) throws SQLException {
        Objects.requireNonNull(server, "server");
        Instant now = now();
        try (PreparedStatement statement = connection.prepareStatement(upsert)) {
            Array queues = connection.createArrayOf("text", server.queues().toArray());
            try {
                statement.setString(1, server.id());
                statement.setString(2, server.name());
                statement.setArray(3, queues);
                statement.setInt(4, server.workerCount());
                statement.setObject(5, Sql.timestamp(now));
                statement.setObject(6, Sql.timestamp(now));
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) {
                        throw new JobStorageException("the heartbeat of server " + server.id() + " stored nothing");
                    }
                    return read(rows);
                }
            } finally {
                queues.free();
            }
        }
    }

    List<ServerStatus> findAll(Connection connection) throws SQLException {
        var servers = new ArrayList<ServerStatus>();
        try (PreparedStatement statement = connection.prepareStatement(selectAll);
                ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                servers.add(read(rows));
            }
        }
        return List.copyOf(servers);
    }

    boolean remove(Connection connection, String serverId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(delete)) {
            statement.setString(1, Objects.requireNonNull(serverId, "serverId"));
            return statement.executeUpdate() > 0;
        }
    }

    int removeSilentFor(Connection connection, Duration timeout) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(deleteSilent)) {
            statement.setObject(1, Sql.timestamp(now().minus(timeout)));
            return statement.executeUpdate();
        }
    }

    boolean acquireMaster(Connection connection, String serverId, Duration leaseDuration) throws SQLException {
        Instant now = now();
        try (PreparedStatement statement = connection.prepareStatement(acquireMaster)) {
            statement.setString(1, Objects.requireNonNull(serverId, "serverId"));
            statement.setObject(2, Sql.timestamp(now.plus(leaseDuration)));
            statement.setObject(3, Sql.timestamp(now));
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() && serverId.equals(rows.getString(1));
            }
        }
    }

    void releaseMaster(Connection connection, String serverId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(releaseMaster)) {
            statement.setString(1, Objects.requireNonNull(serverId, "serverId"));
            statement.executeUpdate();
        }
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static ServerStatus read(ResultSet row) throws SQLException {
        Array queueArray = row.getArray(3);
        List<String> queues;
        try {
            queues = List.of((String[]) queueArray.getArray());
        } finally {
            queueArray.free();
        }
        var server = new ServerInfo(row.getString(1), row.getString(2), queues, row.getInt(4));
        return new ServerStatus(server,
                Sql.instant(row.getObject(5, OffsetDateTime.class)),
                Sql.instant(row.getObject(6, OffsetDateTime.class)));
    }
}
