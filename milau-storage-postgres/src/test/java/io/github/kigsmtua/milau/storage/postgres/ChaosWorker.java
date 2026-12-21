package io.github.kigsmtua.milau.storage.postgres;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.kigsmtua.milau.core.client.JobHandlerRegistry;
import io.github.kigsmtua.milau.core.server.BackgroundJobServer;
import io.github.kigsmtua.milau.core.server.RetryFilter;
import io.github.kigsmtua.milau.core.storage.JobStorageException;
import io.github.kigsmtua.milau.testing.server.ChaosJob;
import io.github.kigsmtua.milau.testing.server.ChaosJobHandler;
import io.github.kigsmtua.milau.testing.server.ExecutionJournal;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;

/**
 * One worker process of {@link PostgresChaosTest}: a background job server on PostgreSQL that runs
 * {@link ChaosJob}s and records them in its own journal. The test starts several, kills some with
 * {@code kill -9}, and stops the rest with SIGTERM, which shuts the server down gracefully.
 *
 * <p>Arguments: JDBC URL, user, password, schema, journal file, server name.
 */
public final class ChaosWorker {

    /** The lease the chaos test's servers use. */
    static final Duration LEASE = Duration.ofSeconds(2);

    private ChaosWorker() {
    }

    /**
     * Runs the worker until the process is killed or terminated.
     *
     * @param args JDBC URL, user, password, schema, journal file, server name
     * @throws Exception if the worker cannot start
     */
    public static void main(String[] args) throws Exception {
        if (args.length != 6) {
            throw new IllegalArgumentException("usage: ChaosWorker jdbcUrl user password schema journal name");
        }
        var config = new HikariConfig();
        config.setJdbcUrl(args[0]);
        config.setUsername(args[1]);
        config.setPassword(args[2]);
        config.setMaximumPoolSize(12);
        // Fail fast while PostgreSQL restarts, and start even if it is down.
        config.setConnectionTimeout(1000);
        config.setValidationTimeout(500);
        config.setInitializationFailTimeout(-1);
        var dataSource = new HikariDataSource(config);
        PostgresJobStorage storage = connect(dataSource, args[3]);
        var journal = new ExecutionJournal(Path.of(args[4]));
        String name = args[5];
        var handler = new ChaosJobHandler(journal, name, () -> false);
        BackgroundJobServer server = BackgroundJobServer.builder(storage,
                        JobHandlerRegistry.builder().register(ChaosJob.class, handler).build())
                .name(name)
                .workerCount(8)
                .pollInterval(Duration.ofMillis(100))
                .leaseDuration(LEASE)
                .heartbeatInterval(Duration.ofMillis(300))
                .shutdownTimeout(Duration.ofSeconds(5))
                .retryFilter(RetryFilter.exponential(Duration.ofMillis(50), Duration.ofMillis(500)))
                .build();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.close();
            try {
                journal.close();
            } catch (IOException e) {
                e.printStackTrace();
            }
            dataSource.close();
        }, "chaos-worker-shutdown"));
        server.start();
        System.out.println("READY " + server.info().id());
        Thread.sleep(Duration.ofDays(1));
    }

    /** Builds the storage, waiting for PostgreSQL if it is restarting. */
    private static PostgresJobStorage connect(HikariDataSource dataSource, String schema) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofMinutes(1).toNanos();
        while (true) {
            try {
                return PostgresJobStorage.builder(dataSource).schema(schema).build();
            } catch (JobStorageException e) {
                if (System.nanoTime() - deadline > 0) {
                    throw e;
                }
                Thread.sleep(200);
            }
        }
    }
}
