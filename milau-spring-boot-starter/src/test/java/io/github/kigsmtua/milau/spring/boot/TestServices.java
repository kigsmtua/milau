package io.github.kigsmtua.milau.spring.boot;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Throwaway PostgreSQL and Redis servers in containers, shared by every test in the JVM and started on
 * first use. Tests isolate themselves under a schema or key prefix of their own.
 */
final class TestServices {

    static final int REDIS_PORT = 6379;

    private static final ReentrantLock LOCK = new ReentrantLock();
    private static final AtomicInteger NAMES = new AtomicInteger();
    private static PostgreSQLContainer postgres;
    private static GenericContainer<?> redis;

    private TestServices() {
    }

    static PostgreSQLContainer postgres() {
        LOCK.lock();
        try {
            if (postgres == null) {
                postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:16-alpine"));
                postgres.start();
            }
            return postgres;
        } finally {
            LOCK.unlock();
        }
    }

    static GenericContainer<?> redis() {
        LOCK.lock();
        try {
            if (redis == null) {
                redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(REDIS_PORT);
                redis.start();
            }
            return redis;
        } finally {
            LOCK.unlock();
        }
    }

    /** A pooled DataSource to the shared PostgreSQL; close it when done. */
    static HikariDataSource dataSource() {
        var config = new HikariConfig();
        config.setJdbcUrl(postgres().getJdbcUrl());
        config.setUsername(postgres().getUsername());
        config.setPassword(postgres().getPassword());
        config.setMaximumPoolSize(8);
        return new HikariDataSource(config);
    }

    /** A schema name or key prefix no other test uses. */
    static String uniqueName(String prefix) {
        return prefix + "_" + NAMES.incrementAndGet();
    }

    static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("condition not met within 20 seconds");
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted", e);
            }
        }
    }
}
