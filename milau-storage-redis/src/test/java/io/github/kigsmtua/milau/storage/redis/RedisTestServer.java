package io.github.kigsmtua.milau.storage.redis;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;
import redis.clients.jedis.ConnectionPoolConfig;
import redis.clients.jedis.RedisClient;
import redis.clients.jedis.params.ScanParams;
import redis.clients.jedis.resps.ScanResult;

/**
 * A throwaway Redis in a container, shared by every test in the JVM and started on first use, with
 * the append-only file on as production needs it. Tests never talk to a Redis on the host. Each test
 * isolates itself under a key prefix of its own.
 */
final class RedisTestServer {

    /** The oldest Redis Milau supports. */
    static final RedisTestServer REDIS_7 = new RedisTestServer("redis:7-alpine");

    /** The newest Redis release. */
    static final RedisTestServer REDIS_8 = new RedisTestServer("redis:8-alpine");

    static final int PORT = 6379;

    private static final AtomicInteger PREFIXES = new AtomicInteger();

    private final String image;
    private final ReentrantLock startLock = new ReentrantLock();
    private GenericContainer<?> container;
    private RedisClient sharedClient;

    private RedisTestServer(String image) {
        this.image = image;
    }

    /** A client shared by the tests on this server; never close it. */
    RedisClient client() {
        startLock.lock();
        try {
            if (container == null) {
                container = new GenericContainer<>(DockerImageName.parse(image))
                        .withCommand("redis-server", "--appendonly", "yes")
                        .withExposedPorts(PORT);
                container.start();
                sharedClient = newClient(32);
            }
            return sharedClient;
        } finally {
            startLock.unlock();
        }
    }

    /** Opens a new client with a pool of its own, for a test that simulates several nodes. */
    RedisClient newClient(int poolSize) {
        client();
        return RedisClient.builder()
                .hostAndPort(container.getHost(), container.getMappedPort(PORT))
                .poolConfig(pool(poolSize))
                .build();
    }

    /**
     * A pool of the given size with a finite maxWait: a pool that waits forever busy-spins its
     * waiting virtual threads, which can starve every carrier thread.
     */
    static ConnectionPoolConfig pool(int poolSize) {
        var pool = new ConnectionPoolConfig();
        pool.setMaxTotal(poolSize);
        pool.setMaxIdle(poolSize);
        pool.setMaxWait(Duration.ofSeconds(30));
        return pool;
    }

    /** A key prefix no other test uses. */
    static String newPrefix() {
        return "milau-test-" + PREFIXES.incrementAndGet();
    }

    /** Every key of a storage. */
    List<String> keys(String keyPrefix) {
        var keys = new ArrayList<String>();
        var params = new ScanParams().match(new RedisKeys(keyPrefix).pattern()).count(1000);
        String cursor = ScanParams.SCAN_POINTER_START;
        do {
            ScanResult<String> page = client().scan(cursor, params);
            keys.addAll(page.getResult());
            cursor = page.getCursor();
        } while (!cursor.equals(ScanParams.SCAN_POINTER_START));
        return keys;
    }

    /** Deletes every key of a storage. */
    void deleteKeys(String keyPrefix) {
        List<String> keys = keys(keyPrefix);
        for (int from = 0; from < keys.size(); from += 1000) {
            client().del(keys.subList(from, Math.min(from + 1000, keys.size())).toArray(String[]::new));
        }
    }
}
