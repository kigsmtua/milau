package io.github.kigsmtua.milau.benchmarks;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import io.github.kigsmtua.milau.storage.postgres.PostgresJobStorage;
import io.github.kigsmtua.milau.storage.redis.RedisJobStorage;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import redis.clients.jedis.ConnectionPoolConfig;
import redis.clients.jedis.RedisClient;

/**
 * A storage to measure. PostgreSQL and Redis run in throwaway containers that belong to this run: the
 * harness has no option to point it at an existing server, because it empties what it measures.
 */
interface Backend extends AutoCloseable {

    /** Connections in the PostgreSQL and Redis pools, whatever the number of producers or workers. */
    int POOL_SIZE = 32;

    /** The storages the harness knows. */
    enum Kind {
        MEMORY("memory", "In-memory"),
        POSTGRES("postgres", "PostgreSQL"),
        REDIS("redis", "Redis, fsync always"),
        REDIS_EVERYSEC("redis-everysec", "Redis, fsync every second");

        private final String option;
        private final String title;

        Kind(String option, String title) {
            this.option = option;
            this.title = title;
        }

        static Kind of(String option) {
            return Arrays.stream(values())
                    .filter(kind -> kind.option.equals(option))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("unknown storage " + option
                            + "; the storages are " + Arrays.stream(values()).map(kind -> kind.option).toList()));
        }

        /** The storage's name in the results. */
        String title() {
            return title;
        }

        /** Starts the storage. */
        Backend open() {
            return switch (this) {
                case MEMORY -> new Memory();
                case POSTGRES -> new Postgres();
                case REDIS -> new Redis("always");
                case REDIS_EVERYSEC -> new Redis("everysec");
            };
        }
    }

    /** Returns an empty storage. The one returned before is no longer used. */
    JobStorage fresh();

    /** What is being measured: the server's version and the settings that matter. */
    String describe();

    @Override
    void close();

    /** {@link InMemoryJobStorage}. */
    final class Memory implements Backend {

        @Override
        public JobStorage fresh() {
            return new InMemoryJobStorage();
        }

        @Override
        public String describe() {
            return "`InMemoryJobStorage` in the benchmark's JVM";
        }

        @Override
        public void close() {
            // Nothing to stop.
        }
    }

    /** PostgreSQL with the image's own configuration, so every commit waits for an fsync. */
    final class Postgres implements Backend {

        private static final String IMAGE = "postgres:18-alpine";
        private static final String SCHEMA = "milau_benchmark";

        private final PostgreSQLContainer container = new PostgreSQLContainer(IMAGE)
                // Testcontainers turns fsync off by default. Run the server as the image ships it.
                .withCommand("postgres");
        private final HikariDataSource dataSource;

        Postgres() {
            container.start();
            var config = new HikariConfig();
            config.setJdbcUrl(container.getJdbcUrl());
            config.setUsername(container.getUsername());
            config.setPassword(container.getPassword());
            config.setMaximumPoolSize(POOL_SIZE);
            dataSource = new HikariDataSource(config);
        }

        @Override
        public JobStorage fresh() {
            execute("drop schema if exists " + SCHEMA + " cascade");
            // Start every iteration from the same place, without the last one's writes to flush.
            execute("checkpoint");
            return PostgresJobStorage.builder(dataSource).schema(SCHEMA).build();
        }

        @Override
        public String describe() {
            return "PostgreSQL " + query("show server_version") + " (`" + IMAGE + "`), `fsync="
                    + query("show fsync") + "`, `synchronous_commit=" + query("show synchronous_commit")
                    + "`, `shared_buffers=" + query("show shared_buffers") + "`; HikariCP pool of " + POOL_SIZE;
        }

        private void execute(String sql) {
            try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
                statement.execute(sql);
            } catch (SQLException e) {
                throw new IllegalStateException(sql, e);
            }
        }

        private String query(String sql) {
            try (var connection = dataSource.getConnection();
                    var statement = connection.createStatement();
                    var result = statement.executeQuery(sql)) {
                result.next();
                return result.getString(1);
            } catch (SQLException e) {
                throw new IllegalStateException(sql, e);
            }
        }

        @Override
        public void close() {
            dataSource.close();
            container.stop();
        }
    }

    /** Redis with the append-only file on. */
    final class Redis implements Backend {

        private static final String IMAGE = "redis:8-alpine";
        private static final int PORT = 6379;

        private final String appendFsync;
        private final GenericContainer<?> container;
        private final RedisClient client;

        Redis(String appendFsync) {
            this.appendFsync = appendFsync;
            this.container = new GenericContainer<>(DockerImageName.parse(IMAGE))
                    .withCommand("redis-server", "--appendonly", "yes", "--appendfsync", appendFsync)
                    .withExposedPorts(PORT);
            container.start();
            var pool = new ConnectionPoolConfig();
            pool.setMaxTotal(POOL_SIZE);
            pool.setMaxIdle(POOL_SIZE);
            pool.setMinIdle(POOL_SIZE);
            pool.setMaxWait(Duration.ofSeconds(30));
            this.client = RedisClient.builder()
                    .hostAndPort(container.getHost(), container.getMappedPort(PORT))
                    .poolConfig(pool)
                    .build();
        }

        @Override
        public JobStorage fresh() {
            client.flushAll();
            return RedisJobStorage.builder(client).keyPrefix("milau-benchmark").build();
        }

        @Override
        public String describe() {
            String version = List.of(client.info("server").split("\r?\n")).stream()
                    .filter(line -> line.startsWith("redis_version:"))
                    .map(line -> line.substring("redis_version:".length()))
                    .findFirst()
                    .orElse("?");
            return "Redis " + version + " (`" + IMAGE + "`), `appendonly yes`, `appendfsync " + appendFsync
                    + "`; Jedis pool of " + POOL_SIZE;
        }

        @Override
        public void close() {
            client.close();
            container.stop();
        }
    }
}
