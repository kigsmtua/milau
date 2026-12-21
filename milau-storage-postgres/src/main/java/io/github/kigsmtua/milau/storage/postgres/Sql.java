package io.github.kigsmtua.milau.storage.postgres;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.regex.Pattern;

/** JDBC helpers shared by the provider. */
final class Sql {

    /** Schema names: a plain lowercase identifier, so it needs no case folding and fits in 63 bytes. */
    private static final Pattern SCHEMA = Pattern.compile("[a-z_][a-z0-9_]{0,62}");

    private Sql() {
    }

    /** Work on a connection that may throw {@link SQLException}. */
    @FunctionalInterface
    interface Work<T> {
        T run() throws SQLException;
    }

    /**
     * Runs {@code work} in a transaction of its own and commits it, or rolls it back if {@code work}
     * throws. The connection's auto-commit mode is restored afterwards. Use it on a connection the
     * provider borrowed, whatever auto-commit mode the pool hands it out in.
     */
    static <T> T ownTransaction(Connection connection, Work<T> work) throws SQLException {
        boolean autoCommit = connection.getAutoCommit();
        if (autoCommit) {
            connection.setAutoCommit(false);
        }
        try {
            T result = work.run();
            connection.commit();
            return result;
        } catch (SQLException | RuntimeException | Error e) {
            rollback(connection, e);
            throw e;
        } finally {
            if (autoCommit) {
                connection.setAutoCommit(true);
            }
        }
    }

    /**
     * Runs {@code work} inside the transaction already open on a caller's connection, leaving the
     * commit or rollback to the caller; on a connection in auto-commit mode it runs {@code work} in a
     * transaction of its own, as {@link #ownTransaction} does.
     */
    static <T> T inTransaction(Connection connection, Work<T> work) throws SQLException {
        return connection.getAutoCommit() ? ownTransaction(connection, work) : work.run();
    }

    /**
     * Runs {@code work} so that it takes effect entirely or not at all: in a transaction of its own
     * on a connection in auto-commit mode, otherwise inside the caller's open transaction under a
     * savepoint, which is rolled back if {@code work} throws. The caller's transaction then goes on
     * as if {@code work} had never run.
     */
    static <T> T atomically(Connection connection, Work<T> work) throws SQLException {
        if (connection.getAutoCommit()) {
            return ownTransaction(connection, work);
        }
        Savepoint savepoint = connection.setSavepoint();
        try {
            T result = work.run();
            connection.releaseSavepoint(savepoint);
            return result;
        } catch (SQLException | RuntimeException | Error e) {
            try {
                connection.rollback(savepoint);
            } catch (SQLException rollback) {
                e.addSuppressed(rollback);
            }
            throw e;
        }
    }

    /**
     * Checks a schema name and returns it quoted for SQL.
     *
     * @throws IllegalArgumentException if it is not a lowercase identifier of at most 63 characters
     */
    static String quoteSchema(String schema) {
        if (schema == null || !SCHEMA.matcher(schema).matches()) {
            throw new IllegalArgumentException("schema must be 1-63 characters of [a-z0-9_], "
                    + "starting with a letter or underscore: '" + schema + "'");
        }
        // Quoted so a name that is also an SQL keyword, such as "user", still works.
        return '"' + schema + '"';
    }

    static OffsetDateTime timestamp(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    static Instant instant(OffsetDateTime timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static void rollback(Connection connection, Throwable cause) {
        try {
            connection.rollback();
        } catch (SQLException e) {
            cause.addSuppressed(e);
        }
    }
}
