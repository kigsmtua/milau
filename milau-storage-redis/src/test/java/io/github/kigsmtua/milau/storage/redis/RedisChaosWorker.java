package io.github.kigsmtua.milau.storage.redis;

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
import redis.clients.jedis.ConnectionPoolConfig;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.RedisClient;

/**
 * One worker process of {@link RedisChaosTest}: a background job server on Redis that runs
 * {@link ChaosJob}s and records them in its own journal. The test starts several, kills some with
 * {@code kill -9}, and stops the rest with SIGTERM, which shuts the server down gracefully.
 *
 * <p>Arguments: Redis host, port, key prefix, journal file, server name.
 */
public final class RedisChaosWorker {

    /** The lease the chaos test's servers use. */
    static final Duration LEASE = Duration.ofSeconds(2);

    private RedisChaosWorker() {
    }

    /**
     * Runs the worker until the process is killed or terminated.
     *
     * @param args Redis host, port, key prefix, journal file, server name
     * @throws Exception if the worker cannot start
     */
    public static void main(String[] args) throws Exception {
        if (args.length != 5) {
            throw new IllegalArgumentException("usage: RedisChaosWorker host port keyPrefix journal name");
        }
        var pool = new ConnectionPoolConfig();
        pool.setMaxTotal(12);
        // Fail fast while Redis restarts.
        pool.setMaxWait(Duration.ofSeconds(1));
        var redis = RedisClient.builder()
                .hostAndPort(args[0], Integer.parseInt(args[1]))
                .clientConfig(DefaultJedisClientConfig.builder()
                        .connectionTimeoutMillis(1000)
                        .socketTimeoutMillis(2000)
                        .build())
                .poolConfig(pool)
                .build();
        RedisJobStorage storage = connect(redis, args[2]);
        var journal = new ExecutionJournal(Path.of(args[3]));
        String name = args[4];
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
            redis.close();
        }, "chaos-worker-shutdown"));
        server.start();
        System.out.println("READY " + server.info().id());
        Thread.sleep(Duration.ofDays(1));
    }

    /** Builds the storage, waiting for Redis if it is restarting. */
    private static RedisJobStorage connect(RedisClient redis, String keyPrefix) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofMinutes(1).toNanos();
        while (true) {
            try {
                return RedisJobStorage.builder(redis).keyPrefix(keyPrefix).build();
            } catch (JobStorageException e) {
                if (System.nanoTime() - deadline > 0) {
                    throw e;
                }
                Thread.sleep(200);
            }
        }
    }
}
