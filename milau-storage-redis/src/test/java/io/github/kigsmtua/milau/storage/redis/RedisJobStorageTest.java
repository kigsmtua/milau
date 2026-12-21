package io.github.kigsmtua.milau.storage.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.job.StateChange;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.json.JobRecordJson;
import io.github.kigsmtua.milau.core.recurring.MissedRunPolicy;
import io.github.kigsmtua.milau.core.recurring.RecurringJob;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import io.github.kigsmtua.milau.core.storage.ClaimRequest;
import io.github.kigsmtua.milau.core.storage.JobAlreadyExistsException;
import io.github.kigsmtua.milau.core.storage.JobStorageException;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.core.storage.RecurringRun;
import io.github.kigsmtua.milau.testing.MutableClock;
import io.github.kigsmtua.milau.testing.TestJobs;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import redis.clients.jedis.CommandArguments;
import redis.clients.jedis.Connection;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.HostAndPort;
import redis.clients.jedis.JedisClientConfig;
import redis.clients.jedis.RedisClient;
import redis.clients.jedis.RedisClusterClient;
import redis.clients.jedis.RedisSentinelClient;
import redis.clients.jedis.providers.ConnectionProvider;

/** What the Redis provider does beyond the conformance suite. */
class RedisJobStorageTest {

    private static final RedisTestServer SERVER = RedisTestServer.REDIS_7;
    private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");
    private static final String QUEUE = "redis-test";
    private static final Duration LEASE = Duration.ofSeconds(30);

    private final MutableClock clock = new MutableClock(START);
    private final List<String> prefixes = new ArrayList<>();

    @AfterEach
    void deleteKeys() {
        prefixes.forEach(SERVER::deleteKeys);
    }

    private RedisJobStorage newStorage() {
        String prefix = RedisTestServer.newPrefix();
        prefixes.add(prefix);
        return RedisJobStorage.builder(SERVER.client()).keyPrefix(prefix).clock(clock).build();
    }

    private static ClaimRequest claimRequest(String owner, int limit) {
        return new ClaimRequest(QUEUE, owner, limit, LEASE);
    }

    @Nested
    class Builder {

        @Test
        void refusesAKeyPrefixThatIsNotPlain() {
            var builder = RedisJobStorage.builder(SERVER.client());
            for (String prefix : List.of("", "has{brace}", "glob*", "with space", "x".repeat(65))) {
                assertThatThrownBy(() -> builder.keyPrefix(prefix)).as(prefix)
                        .isInstanceOf(IllegalArgumentException.class);
            }
            assertThat(builder.keyPrefix("tenant-1:milau.v1_x").build().keyPrefix()).isEqualTo("tenant-1:milau.v1_x");
        }

        @Test
        void failsWhenRedisCannotBeReached() throws IOException {
            try (RedisClient unreachable = RedisClient.builder()
                    .hostAndPort("localhost", freePort())
                    .clientConfig(DefaultJedisClientConfig.builder().connectionTimeoutMillis(500).build())
                    .poolConfig(RedisTestServer.pool(2))
                    .build()) {
                assertThatThrownBy(() -> RedisJobStorage.builder(unreachable).build())
                        .isInstanceOf(JobStorageException.class)
                        .hasMessageContaining("cannot connect to Redis");
            }
        }

        @Test
        void warnsOfAPoolThatWaitsForeverForAConnection() {
            assertThat(RedisJobStorage.Builder.unboundedPoolWait(SERVER.client())).as("finite maxWait").isEmpty();
            try (RedisClient waitsForever = RedisClient.builder()
                    .hostAndPort("localhost", RedisTestServer.PORT)
                    .build()) {
                assertThat(RedisJobStorage.Builder.unboundedPoolWait(waitsForever)).hasValueSatisfying(
                        warning -> assertThat(warning).contains("maxWait"));
            }
        }

        @Test
        void buildsWithoutAPoolWarningOnACustomConnectionProvider() {
            try (RedisClient custom = RedisClient.builder().connectionProvider(new BorrowingProvider()).build()) {
                assertThat(RedisJobStorage.Builder.unboundedPoolWait(custom)).as("cannot tell").isEmpty();
                String prefix = RedisTestServer.newPrefix();
                prefixes.add(prefix);
                assertThat(RedisJobStorage.builder(custom).keyPrefix(prefix).build()).isNotNull();
            }
            try (RedisSentinelClient sentinel = RedisSentinelClient.builder()
                            .masterName("primary")
                            .sentinels(Set.of(new HostAndPort("localhost", 26379)))
                            .connectionProvider(new BorrowingProvider())
                            .build()) {
                assertThat(RedisJobStorage.Builder.unboundedPoolWait(sentinel)).as("cannot tell").isEmpty();
            }
        }

        /** A connection provider of the application's own, borrowing from the shared client's pool. */
        private static final class BorrowingProvider implements ConnectionProvider {

            @Override
            public Connection getConnection() {
                return SERVER.client().getPool().getResource();
            }

            @Override
            public Connection getConnection(CommandArguments args) {
                return getConnection();
            }

            @Override
            public void close() {}
        }

        @Test
        void warnsOfASentinelPoolThatWaitsForeverForAConnection() {
            try (var redis = redisContainer("redis-server --port 6379 --protected-mode no --daemonize yes"
                            + " && printf 'protected-mode no\\nsentinel monitor primary 127.0.0.1 6379 1\\n'"
                            + " > /tmp/sentinel.conf && exec redis-sentinel /tmp/sentinel.conf --port 26379",
                    ".*\\+monitor master primary.*", 6379, 26379)) {
                redis.start();
                var sentinels = Set.of(new HostAndPort(redis.getHost(), redis.getMappedPort(26379)));
                try (RedisSentinelClient waitsForever = RedisSentinelClient.builder()
                                .masterName("primary")
                                .sentinels(sentinels)
                                .clientConfig(mappedPrimary(redis))
                                .build();
                        RedisSentinelClient finite = RedisSentinelClient.builder()
                                .masterName("primary")
                                .sentinels(sentinels)
                                .clientConfig(mappedPrimary(redis))
                                .poolConfig(RedisTestServer.pool(2))
                                .build()) {
                    assertThat(RedisJobStorage.Builder.unboundedPoolWait(waitsForever)).hasValueSatisfying(
                            warning -> assertThat(warning).contains("maxWait"));
                    assertThat(RedisJobStorage.Builder.unboundedPoolWait(finite)).as("finite maxWait").isEmpty();
                }
            }
        }

        @Test
        void warnsOfAClusterPoolThatWaitsForeverForAConnection() {
            try (var redis = redisContainer("redis-server --port 6379 --protected-mode no --daemonize yes"
                            + " --cluster-enabled yes --cluster-announce-ip 127.0.0.1"
                            + " && until redis-cli cluster addslotsrange 0 16383; do sleep 0.1; done"
                            + " && echo cluster-ready && exec tail -f /dev/null",
                    ".*cluster-ready.*", 6379)) {
                redis.start();
                var nodes = Set.of(new HostAndPort(redis.getHost(), redis.getMappedPort(6379)));
                try (RedisClusterClient waitsForever = RedisClusterClient.builder()
                                .nodes(nodes)
                                .clientConfig(mappedPrimary(redis))
                                .build();
                        RedisClusterClient finite = RedisClusterClient.builder()
                                .nodes(nodes)
                                .clientConfig(mappedPrimary(redis))
                                .poolConfig(RedisTestServer.pool(2))
                                .build()) {
                    assertThat(waitsForever.getClusterNodes()).isNotEmpty();
                    assertThat(RedisJobStorage.Builder.unboundedPoolWait(waitsForever)).hasValueSatisfying(
                            warning -> assertThat(warning).contains("maxWait"));
                    assertThat(RedisJobStorage.Builder.unboundedPoolWait(finite)).as("finite maxWait").isEmpty();
                }
            }
        }

        private static GenericContainer<?> redisContainer(String script, String readyLog, Integer... ports) {
            return new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
                    .withCommand("sh", "-c", script)
                    .withExposedPorts(ports)
                    .waitingFor(Wait.forLogMessage(readyLog, 1));
        }

        /** Reaches the primary the container announces as 127.0.0.1:6379 through its mapped port. */
        private static JedisClientConfig mappedPrimary(GenericContainer<?> redis) {
            var announced = new HostAndPort("127.0.0.1", 6379);
            var mapped = new HostAndPort(redis.getHost(), redis.getMappedPort(6379));
            return DefaultJedisClientConfig.builder()
                    .hostAndPortMapper(node -> node.equals(announced) ? mapped : node)
                    .build();
        }

        @Test
        void reportsConfigurationThatCanLoseJobs() {
            RedisClient redis = SERVER.client();
            assertThat(RedisJobStorage.Builder.durabilityRisks(redis)).as("append-only, no eviction").isEmpty();
            try {
                redis.configSet("maxmemory-policy", "allkeys-lru");
                redis.configSet("appendonly", "no");
                assertThat(RedisJobStorage.Builder.durabilityRisks(redis)).satisfiesExactly(
                        aof -> assertThat(aof).contains("appendonly yes"),
                        eviction -> assertThat(eviction).contains("maxmemory-policy allkeys-lru"));
            } finally {
                redis.configSet("appendonly", "yes");
                redis.configSet("maxmemory-policy", "noeviction");
            }
        }
    }

    @Nested
    class Keys {

        @Test
        void storagesWithDifferentPrefixesDoNotSeeEachOther() {
            RedisJobStorage one = newStorage();
            RedisJobStorage other = newStorage();
            Job job = one.create(TestJobs.enqueued(QUEUE, clock));

            assertThat(other.find(job.id())).isEmpty();
            assertThat(other.claim(claimRequest("worker", 10))).isEmpty();
            assertThat(other.findByState(JobState.ENQUEUED, PageRequest.first(10)).total()).isZero();
            assertThat(one.claim(claimRequest("worker", 10))).hasSize(1);
        }

        @Test
        void aJobLeavesOnlyTheKeysOfItsCurrentState() {
            RedisJobStorage storage = newStorage();
            String tag = "{" + storage.keyPrefix() + "}:";
            Job job = storage.create(TestJobs.enqueued(QUEUE, clock));
            assertThat(SERVER.keys(storage.keyPrefix())).containsExactlyInAnyOrder(
                    tag + "job:" + job.id(), tag + "state:ENQUEUED", tag + "ready:" + QUEUE);

            Job claimed = storage.claim(claimRequest("worker", 1)).getFirst();
            assertThat(SERVER.keys(storage.keyPrefix())).containsExactlyInAnyOrder(
                    tag + "job:" + job.id(), tag + "state:PROCESSING", tag + "ready:" + QUEUE, tag + "leases");

            storage.complete(claimed);
            assertThat(SERVER.keys(storage.keyPrefix())).containsExactlyInAnyOrder(
                    tag + "job:" + job.id(), tag + "state:SUCCEEDED", tag + "ended:SUCCEEDED");

            assertThat(storage.purge(JobState.SUCCEEDED, Duration.ZERO, 10)).isEqualTo(1);
            assertThat(SERVER.keys(storage.keyPrefix())).isEmpty();
        }

        @Test
        void deletingARecurringJobLeavesItsRunsButNoOtherKey() {
            RedisJobStorage storage = newStorage();
            var definition = new RecurringJobDefinition("report", Schedule.every(Duration.ofMinutes(1)), TestJobs.TYPE,
                    QUEUE, "report", "{}", List.of(), Map.of(), 0, MissedRunPolicy.RUN_ONCE);
            RecurringJob recurring = storage.saveRecurringJob(definition);
            Job run = storage.scheduleRecurringRuns(recurring,
                    List.of(new RecurringRun(recurring.nextRunAt(), definition.newRun(recurring.nextRunAt(), clock))),
                    recurring.nextRunAt().plusSeconds(60)).created().getFirst();

            assertThat(storage.deleteRecurringJob("report")).isTrue();

            String tag = "{" + storage.keyPrefix() + "}:";
            assertThat(SERVER.keys(storage.keyPrefix())).containsExactlyInAnyOrder(
                    tag + "job:" + run.id(), tag + "state:SCHEDULED", tag + "ready:" + QUEUE);
        }
    }

    @Nested
    class Claims {

        @Test
        void aClaimerThatDiesAfterReservingLeavesTheJobsToOthersOnceTheLeaseWouldHaveEnded() {
            RedisJobStorage storage = newStorage();
            Job job = storage.create(TestJobs.enqueued(QUEUE, clock));
            var keys = new RedisKeys(storage.keyPrefix());
            // The first half of a claim, as a claimer that dies before the second half would leave it.
            Scripts.RESERVE.run(SERVER.client(), List.of(keys.ready(QUEUE)), List.of(keys.prefix(),
                    Replies.micros(START), "10", Replies.micros(START.plus(LEASE))));

            assertThat(storage.claim(claimRequest("worker-2", 10))).isEmpty();
            assertThat(storage.find(job.id())).contains(job);

            clock.set(START.plus(LEASE));
            Job claimed = storage.claim(claimRequest("worker-2", 10)).getFirst();
            assertThat(claimed.id()).isEqualTo(job.id());
            assertThat(claimed.attempt()).isEqualTo(1);
            assertThat(claimed.history()).extracting(StateChange::state)
                    .containsExactly(JobState.ENQUEUED, JobState.PROCESSING);
        }

        @Test
        void aJobThatCannotBeReadDoesNotStopItsQueue() {
            RedisJobStorage storage = newStorage();
            Job broken = storage.create(TestJobs.enqueued(QUEUE, clock));
            clock.advance(Duration.ofMillis(1));
            Job fine = storage.create(TestJobs.enqueued(QUEUE, clock));
            SERVER.client().hset(new RedisKeys(storage.keyPrefix()).job(broken.id()), "history", "not json");

            assertThat(storage.claim(claimRequest("worker", 10))).extracting(Job::id).containsExactly(fine.id());
            assertThatThrownBy(() -> storage.find(broken.id()))
                    .isInstanceOf(JobStorageException.class)
                    .hasMessageContaining("cannot read");
        }
    }

    @Nested
    class Batches {

        @Test
        void aBatchLargerThanOneScriptIsStoredWhole() {
            RedisJobStorage storage = newStorage();
            List<Job> jobs = new ArrayList<>();
            for (int i = 0; i < RedisJobStorage.CREATE_BATCH * 2 + 7; i++) {
                jobs.add(TestJobs.enqueued(QUEUE, clock));
            }

            List<Job> stored = storage.createAll(jobs);

            assertThat(stored).hasSize(jobs.size());
            assertThat(storage.findByState(JobState.ENQUEUED, PageRequest.first(1)).total()).isEqualTo(jobs.size());
            assertThat(storage.find(jobs.getLast().id())).contains(stored.getLast());
            var keys = new RedisKeys(storage.keyPrefix());
            assertThat(SERVER.client().hget(keys.job(jobs.getFirst().id()), "staged")).isNull();
            assertThat(SERVER.client().ttl(keys.job(jobs.getFirst().id()))).as("no expiry").isEqualTo(-1);
        }

        @Test
        void aLargeBatchWithATakenIdInItsLastStepStoresNothing() {
            RedisJobStorage storage = newStorage();
            Job existing = storage.create(TestJobs.enqueued(QUEUE, clock));
            List<Job> jobs = new ArrayList<>();
            for (int i = 0; i < RedisJobStorage.CREATE_BATCH * 2; i++) {
                jobs.add(TestJobs.enqueued(QUEUE, clock));
            }
            jobs.add(Job.enqueued(existing.descriptor()));

            assertThatThrownBy(() -> storage.createAll(jobs)).isInstanceOf(JobAlreadyExistsException.class);

            String tag = "{" + storage.keyPrefix() + "}:";
            assertThat(SERVER.keys(storage.keyPrefix())).containsExactlyInAnyOrder(
                    tag + "job:" + existing.id(), tag + "state:ENQUEUED", tag + "ready:" + QUEUE);
        }

        @Test
        void aStagedJobIsInvisibleAndKeepsItsId() {
            RedisJobStorage storage = newStorage();
            Job job = TestJobs.enqueued(QUEUE, clock);
            var keys = new RedisKeys(storage.keyPrefix());
            var args = new ArrayList<String>(List.of(keys.prefix(), "staged", "60000", "1"));
            new JobHash(new JobRecordJson(new JacksonJsonMapper())).addNewJob(args, job);
            Scripts.CREATE.run(SERVER.client(), List.of(keys.job(job.id())), args);

            assertThat(storage.find(job.id())).isEmpty();
            assertThat(storage.claim(claimRequest("worker", 10))).isEmpty();
            assertThat(storage.findByState(JobState.ENQUEUED, PageRequest.first(10)).total()).isZero();
            assertThatThrownBy(() -> storage.create(job)).isInstanceOf(JobAlreadyExistsException.class);
            assertThat(SERVER.client().pttl(keys.job(job.id()))).isPositive();
        }
    }

    @Nested
    class Failures {

        @Test
        void scriptsAreLoadedAgainWhenRedisHasForgottenThem() {
            RedisJobStorage storage = newStorage();
            storage.create(TestJobs.enqueued(QUEUE, clock));

            SERVER.client().scriptFlush();

            assertThat(storage.claim(claimRequest("worker", 10))).hasSize(1);
        }

        @Test
        void aRedisErrorIsAJobStorageException() {
            RedisClient client = SERVER.newClient(2);
            RedisJobStorage storage = RedisJobStorage.builder(client).keyPrefix(RedisTestServer.newPrefix())
                    .clock(clock).build();
            client.close();

            assertThatThrownBy(() -> storage.create(TestJobs.enqueued(QUEUE, clock)))
                    .isInstanceOf(JobStorageException.class)
                    .hasMessageContaining("cannot create job");
            assertThatThrownBy(() -> storage.claim(claimRequest("worker", 1)))
                    .isInstanceOf(JobStorageException.class);
        }
    }

    private static int freePort() throws IOException {
        try (var socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
