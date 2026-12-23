package io.github.kigsmtua.milau.storage.postgres;

import io.github.kigsmtua.milau.core.storage.JobStorageException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Brings a schema up to the newest version this code knows, by applying the versioned SQL files in
 * {@code migrations/} in order and recording each in the {@value #HISTORY_TABLE} table.
 *
 * <p>All pending migrations are applied in one transaction under a transaction-level advisory lock
 * keyed by the schema name, so several nodes starting at once apply each migration exactly once and
 * a failed migration leaves the schema unchanged. Each applied migration's checksum is checked on
 * every startup, so an edited migration is refused instead of silently diverging. Migrations a newer
 * Milau applied are left alone, so older nodes keep running during a rolling upgrade.
 */
final class SchemaMigrations {

    /** The table that records applied migrations. */
    static final String HISTORY_TABLE = "milau_schema_migrations";

    /**
     * Every migration, in order. Each is a file in {@code migrations/} next to this class, named
     * {@code V<version>__<name>.sql}. Never change or remove one that has shipped; add the next.
     */
    static final List<Migration> MIGRATIONS = List.of(
            new Migration(1, "create jobs", "V1__create_jobs.sql"),
            new Migration(2, "create servers", "V2__create_servers.sql"),
            new Migration(3, "create recurring jobs", "V3__create_recurring_jobs.sql"),
            new Migration(4, "create job logs", "V4__create_job_logs.sql"));

    private static final Logger LOG = LoggerFactory.getLogger(SchemaMigrations.class);
    private static final String LOCK_PREFIX = "milau-schema-migrations:";

    private SchemaMigrations() {
    }

    /**
     * One versioned SQL file.
     *
     * @param version its version, counting from 1 with no gaps
     * @param description what it does
     * @param file the file name in {@code migrations/}
     */
    record Migration(int version, String description, String file) {

        /** Validates the version and names. */
        Migration {
            if (version < 1) {
                throw new IllegalArgumentException("migration versions count from 1: " + version);
            }
            Objects.requireNonNull(description, "description");
            Objects.requireNonNull(file, "file");
        }

        /** Reads the file, with line endings normalized so the checksum does not depend on them. */
        String sql() {
            try (InputStream in = SchemaMigrations.class.getResourceAsStream("migrations/" + file)) {
                if (in == null) {
                    throw new IllegalStateException("migration " + file + " is missing from the classpath");
                }
                return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
            } catch (IOException e) {
                throw new IllegalStateException("cannot read migration " + file, e);
            }
        }

        /** The SHA-256 of the normalized file, in hex. */
        String checksum() {
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256")
                        .digest(sql().getBytes(StandardCharsets.UTF_8));
                return HexFormat.of().formatHex(digest);
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException("SHA-256 is unavailable", e);
            }
        }
    }

    /**
     * Applies every pending migration to {@code schema}, creating the schema if it does not exist.
     *
     * @param connection a connection this method may use for one transaction; its auto-commit mode
     *     is restored afterwards
     * @param schema the schema name
     * @throws JobStorageException if a migration fails or an applied one was changed
     */
    static void migrate(Connection connection, String schema) {
        String quoted = Sql.quoteSchema(schema);
        try {
            Sql.ownTransaction(connection, () -> {
                try (var lock = connection.prepareStatement("select pg_advisory_xact_lock(hashtext(?))")) {
                    lock.setString(1, LOCK_PREFIX + schema);
                    lock.execute();
                }
                if (!schemaExists(connection, schema)) {
                    try (var create = connection.createStatement()) {
                        create.execute("create schema " + quoted);
                    }
                }
                try (var setup = connection.createStatement()) {
                    // Local to this transaction, so a pooled connection keeps its own search_path.
                    setup.execute("set local search_path to " + quoted);
                    setup.execute("create table if not exists " + HISTORY_TABLE + " ("
                            + "version integer primary key, "
                            + "description text not null, "
                            + "checksum text not null, "
                            + "applied_at timestamptz not null default now())");
                }
                Map<Integer, String> applied = applied(connection, quoted);
                for (Migration migration : MIGRATIONS) {
                    String recorded = applied.get(migration.version());
                    if (recorded == null) {
                        apply(connection, schema, quoted, migration);
                    } else if (!recorded.equals(migration.checksum())) {
                        throw new JobStorageException("migration " + migration.file() + " in schema "
                                + schema + " was changed after it was applied: recorded checksum "
                                + recorded + ", file checksum " + migration.checksum());
                    }
                }
                return null;
            });
        } catch (SQLException e) {
            throw new JobStorageException("cannot migrate the Milau schema " + schema, e);
        }
    }

    /**
     * Checks that {@code schema} holds every migration this code knows, without changing anything,
     * for deployments that apply the migrations themselves.
     *
     * @param connection a connection to read with
     * @param schema the schema name
     * @throws JobStorageException if a migration is missing or was changed after it was applied
     */
    static void verify(Connection connection, String schema) {
        String quoted = Sql.quoteSchema(schema);
        try {
            if (!tableExists(connection, schema, HISTORY_TABLE)) {
                throw new JobStorageException("schema " + schema + " has no Milau tables; apply the "
                        + "migrations or let PostgresJobStorage apply them on startup");
            }
            Map<Integer, String> applied = applied(connection, quoted);
            for (Migration migration : MIGRATIONS) {
                String recorded = applied.get(migration.version());
                if (recorded == null) {
                    throw new JobStorageException("schema " + schema + " lacks migration "
                            + migration.file() + "; apply it before starting Milau");
                }
                if (!recorded.equals(migration.checksum())) {
                    throw new JobStorageException("migration " + migration.file() + " in schema "
                            + schema + " differs from the one this version of Milau ships");
                }
            }
        } catch (SQLException e) {
            throw new JobStorageException("cannot read the Milau schema version of " + schema, e);
        }
    }

    private static void apply(Connection connection, String schema, String quoted, Migration migration)
            throws SQLException {
        LOG.info("Applying Milau migration {} ({}) to schema {}",
                migration.version(), migration.description(), schema);
        try (var statement = connection.createStatement()) {
            statement.execute(migration.sql());
        }
        try (var record = connection.prepareStatement("insert into " + quoted + "." + HISTORY_TABLE
                + " (version, description, checksum) values (?, ?, ?)")) {
            record.setInt(1, migration.version());
            record.setString(2, migration.description());
            record.setString(3, migration.checksum());
            record.executeUpdate();
        }
    }

    private static Map<Integer, String> applied(Connection connection, String quoted) throws SQLException {
        var applied = new LinkedHashMap<Integer, String>();
        try (var query = connection.prepareStatement(
                        "select version, checksum from " + quoted + "." + HISTORY_TABLE + " order by version");
                var rows = query.executeQuery()) {
            while (rows.next()) {
                applied.put(rows.getInt(1), rows.getString(2));
            }
        }
        return applied;
    }

    private static boolean schemaExists(Connection connection, String schema) throws SQLException {
        try (var query = connection.prepareStatement("select 1 from pg_namespace where nspname = ?")) {
            query.setString(1, schema);
            try (var rows = query.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static boolean tableExists(Connection connection, String schema, String table)
            throws SQLException {
        try (var query = connection.prepareStatement(
                "select 1 from pg_tables where schemaname = ? and tablename = ?")) {
            query.setString(1, schema);
            query.setString(2, table);
            try (var rows = query.executeQuery()) {
                return rows.next();
            }
        }
    }
}
