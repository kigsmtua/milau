package io.github.kigsmtua.milau.storage.postgres;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * A throwaway PostgreSQL in a container, shared by every test in the JVM and started on first use.
 * Tests never talk to a database on the host. Each test isolates itself in a schema of its own.
 */
final class PostgresTestDatabase {

    /** The oldest PostgreSQL Milau supports. */
    static final PostgresTestDatabase POSTGRES_16 = new PostgresTestDatabase("postgres:16-alpine");

    /** The newest PostgreSQL release. */
    static final PostgresTestDatabase POSTGRES_18 = new PostgresTestDatabase("postgres:18-alpine");

    private static final AtomicInteger SCHEMAS = new AtomicInteger();

    private final String image;
    private final ReentrantLock startLock = new ReentrantLock();
    private PostgreSQLContainer container;
    private HikariDataSource sharedPool;

    private PostgresTestDatabase(String image) {
        this.image = image;
    }

    /** A pool shared by the tests on this database; never close it. */
    DataSource dataSource() {
        startLock.lock();
        try {
            if (container == null) {
                container = new PostgreSQLContainer(image)
                        // Room for the shared pool and the pools concurrency tests open.
                        .withCommand("postgres", "-c", "max_connections=200");
                container.start();
                sharedPool = pool(16, config -> config.setPoolName("milau-test-shared"));
            }
            return sharedPool;
        } finally {
            startLock.unlock();
        }
    }

    /** Opens a new pool, for a test that simulates several nodes or needs special settings. */
    HikariDataSource newPool(int size, Consumer<HikariConfig> customizer) {
        dataSource();
        return pool(size, customizer);
    }

    private HikariDataSource pool(int size, Consumer<HikariConfig> customizer) {
        var config = new HikariConfig();
        config.setJdbcUrl(container.getJdbcUrl());
        config.setUsername(container.getUsername());
        config.setPassword(container.getPassword());
        config.setMaximumPoolSize(size);
        customizer.accept(config);
        return new HikariDataSource(config);
    }

    /** A schema name no other test uses. */
    static String newSchemaName() {
        return "milau_test_" + SCHEMAS.incrementAndGet();
    }

    /** Drops a test's schema and everything in it. */
    void dropSchema(String schema) throws SQLException {
        try (Connection connection = dataSource().getConnection();
                var statement = connection.createStatement()) {
            statement.execute("drop schema if exists " + Sql.quoteSchema(schema) + " cascade");
        }
    }
}
