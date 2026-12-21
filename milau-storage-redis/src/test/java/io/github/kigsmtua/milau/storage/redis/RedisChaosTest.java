package io.github.kigsmtua.milau.storage.redis;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import io.github.kigsmtua.milau.core.client.JobClient;
import io.github.kigsmtua.milau.core.client.JobOptions;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.storage.JobStorageException;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.testing.server.ChaosJob;
import io.github.kigsmtua.milau.testing.server.ExecutionJournal;
import io.github.kigsmtua.milau.testing.server.ExecutionJournal.Execution;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.RedisClient;
import redis.clients.jedis.exceptions.JedisException;

/**
 * The server chaos suite on Redis: several worker processes run the same queue while some are killed
 * with {@code kill -9} in the middle of jobs and replaced, and Redis itself is killed with SIGKILL and
 * started again from its append-only file. Afterwards every job must have succeeded, and the
 * workers' journals must show that no job ever ran in two places at once.
 *
 * <p>Each worker is a separate JVM running {@link RedisChaosWorker}. Redis runs in a container bound
 * to a fixed host port, so it comes back at the same address after its restart, with
 * {@code appendfsync always}, so every write it acknowledged survives the kill.
 */
@Tag("chaos")
class RedisChaosTest {

    private static final String KEY_PREFIX = "milau-chaos";
    private static final int WORKERS = 4;
    private static final int KILLS = 5;
    private static final int RESTART_AT_KILL = 2;
    private static final Duration REDIS_DOWN = Duration.ofSeconds(3);
    /** Jobs are created in rounds below what the workers can run, so the queue stays short. */
    private static final int JOBS_PER_ROUND = 4;
    private static final Duration ROUND = Duration.ofMillis(250);
    private static final Duration DEADLINE = Duration.ofMinutes(3);

    private final List<Worker> workers = new ArrayList<>();
    private Path dir;
    private int port;
    private GenericContainer<?> redis;

    /** A worker process and its files. */
    private record Worker(String name, Process process, Path journal, Path log) {
    }

    @Test
    void noJobIsLostOrRunTwiceAtOnceWhenWorkersAreKilledAndRedisRestarts(@TempDir Path tempDir) throws Exception {
        dir = tempDir;
        long seed = System.nanoTime();
        System.out.println("RedisChaosTest seed " + seed);
        var random = new Random(seed);
        port = freePort();
        redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
                .withCommand("redis-server", "--appendonly", "yes", "--appendfsync", "always")
                .withExposedPorts(RedisTestServer.PORT)
                .withCreateContainerCmdModifier(command -> command.getHostConfig().withPortBindings(
                        new PortBinding(Ports.Binding.bindPort(port), new ExposedPort(RedisTestServer.PORT))));
        redis.start();
        try (RedisClient client = RedisClient.builder()
                .hostAndPort(redis.getHost(), port)
                .clientConfig(DefaultJedisClientConfig.builder()
                        .connectionTimeoutMillis(1000)
                        .socketTimeoutMillis(2000)
                        .build())
                .poolConfig(RedisTestServer.pool(8))
                .build()) {
            RedisJobStorage storage = RedisJobStorage.builder(client).keyPrefix(KEY_PREFIX).build();
            for (int i = 0; i < WORKERS; i++) {
                startWorker();
            }

            var jobClient = new JobClient(storage);
            List<JobId> ids = new CopyOnWriteArrayList<>();
            var producing = new AtomicBoolean(true);
            Thread producer = Thread.ofVirtual().name("chaos-producer").start(() -> {
                var durations = new Random(seed + 1);
                while (producing.get()) {
                    for (int i = 0; i < JOBS_PER_ROUND; i++) {
                        try {
                            // Most jobs outlive a lease, so leases are renewed while they run.
                            ids.add(jobClient.enqueue(new ChaosJob(300 + durations.nextInt(3000)),
                                    JobOptions.defaults().withMaxRetries(100)));
                        } catch (JobStorageException e) {
                            // Redis is restarting; the job may or may not exist. Either way every
                            // stored job is checked at the end.
                        }
                    }
                    try {
                        Thread.sleep(ROUND);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            });

            Thread.sleep(2000);
            for (int kill = 0; kill < KILLS; kill++) {
                Thread.sleep(800 + random.nextInt(800));
                List<Worker> alive = workers.stream().filter(worker -> worker.process().isAlive()).toList();
                Worker victim = alive.get(random.nextInt(alive.size()));
                victim.process().destroyForcibly(); // SIGKILL: no shutdown hook, no graceful stop
                assertThat(victim.process().waitFor(10, TimeUnit.SECONDS)).isTrue();
                startWorker();
                if (kill == RESTART_AT_KILL) {
                    restartRedis(client);
                }
            }
            producing.set(false);
            producer.join();

            awaitEveryJobSucceeded(storage, ids);
            stopWorkersGracefully();

            List<Path> journals = workers.stream().map(Worker::journal).filter(Files::exists).toList();
            List<Execution> executions = ExecutionJournal.read(journals);
            assertThat(ExecutionJournal.overlaps(executions)).as("jobs that ran twice at once").isEmpty();
            Set<JobId> completed = executions.stream()
                    .filter(execution -> "ok".equals(execution.outcome()))
                    .map(Execution::jobId)
                    .collect(Collectors.toSet());
            assertThat(completed).as("jobs that ran to the end").containsAll(ids);
            assertThat(executions.size()).as("attempts, more than jobs because of the chaos")
                    .isGreaterThan(ids.size());
            System.out.printf("RedisChaosTest: %d jobs, %d attempts, %d workers killed, 1 Redis kill and restart%n",
                    ids.size(), executions.size(), KILLS);
        } catch (AssertionError | RuntimeException e) {
            printWorkerLogs();
            throw e;
        } finally {
            workers.forEach(worker -> worker.process().destroyForcibly());
            redis.stop();
        }
    }

    private void startWorker() throws IOException {
        String name = "worker-" + workers.size();
        Path journal = dir.resolve(name + ".tsv");
        Path log = dir.resolve(name + ".log");
        String java = ProcessHandle.current().info().command().orElseThrow();
        Process process = new ProcessBuilder(java,
                "-cp", System.getProperty("java.class.path"),
                "-Dorg.slf4j.simpleLogger.defaultLogLevel=info",
                "-Dorg.slf4j.simpleLogger.showDateTime=true",
                RedisChaosWorker.class.getName(),
                redis.getHost(), Integer.toString(port), KEY_PREFIX, journal.toString(), name)
                .redirectErrorStream(true)
                .redirectOutput(log.toFile())
                .start();
        workers.add(new Worker(name, process, journal, log));
    }

    /**
     * Kills Redis with SIGKILL, keeps it down a while, and starts it again: it reloads its data from
     * the append-only file.
     */
    private void restartRedis(RedisClient client) throws InterruptedException {
        var docker = redis.getDockerClient();
        docker.killContainerCmd(redis.getContainerId()).withSignal("SIGKILL").exec();
        Thread.sleep(REDIS_DOWN);
        docker.startContainerCmd(redis.getContainerId()).exec();
        long deadline = System.nanoTime() + Duration.ofMinutes(1).toNanos();
        while (true) {
            try {
                // PING answers LOADING while the append-only file is still being read.
                if ("PONG".equals(client.ping())) {
                    return;
                }
            } catch (JedisException e) {
                if (System.nanoTime() - deadline > 0) {
                    throw new AssertionError("Redis did not come back after its restart", e);
                }
            }
            Thread.sleep(200);
        }
    }

    /** Waits until every stored job, including any whose creation was cut off, succeeded. */
    private void awaitEveryJobSucceeded(RedisJobStorage storage, List<JobId> ids) throws InterruptedException {
        long deadline = System.nanoTime() + DEADLINE.toNanos();
        while (true) {
            try {
                Map<JobState, Long> counts = new EnumMap<>(JobState.class);
                for (JobState state : JobState.values()) {
                    counts.put(state, storage.findByState(state, PageRequest.first(1)).total());
                }
                long unfinished = counts.entrySet().stream()
                        .filter(entry -> entry.getKey() != JobState.SUCCEEDED)
                        .mapToLong(Map.Entry::getValue)
                        .sum();
                if (unfinished == 0 && counts.get(JobState.SUCCEEDED) >= ids.size()) {
                    for (JobId id : ids) {
                        assertThat(storage.find(id)).as("job " + id).hasValueSatisfying(
                                job -> assertThat(job.state()).isEqualTo(JobState.SUCCEEDED));
                    }
                    return;
                }
                if (System.nanoTime() - deadline > 0) {
                    throw new AssertionError("not every job succeeded within " + DEADLINE + ": " + counts);
                }
            } catch (JobStorageException e) {
                // Redis may still be loading; ask again.
            }
            Thread.sleep(200);
        }
    }

    /** Sends SIGTERM to every live worker: their shutdown hooks close the servers gracefully. */
    private void stopWorkersGracefully() throws InterruptedException {
        List<Worker> alive = workers.stream().filter(worker -> worker.process().isAlive()).toList();
        alive.forEach(worker -> worker.process().destroy());
        for (Worker worker : alive) {
            assertThat(worker.process().waitFor(30, TimeUnit.SECONDS)).as(worker.name() + " stopped").isTrue();
        }
    }

    private void printWorkerLogs() {
        for (Worker worker : workers) {
            try {
                List<String> lines = Files.readAllLines(worker.log(), StandardCharsets.UTF_8);
                System.out.println("---- " + worker.name() + " (last 40 lines)");
                lines.subList(Math.max(0, lines.size() - 40), lines.size()).forEach(System.out::println);
            } catch (IOException e) {
                System.out.println("---- " + worker.name() + ": no log: " + e);
            }
        }
    }

    private static int freePort() throws IOException {
        try (var socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
