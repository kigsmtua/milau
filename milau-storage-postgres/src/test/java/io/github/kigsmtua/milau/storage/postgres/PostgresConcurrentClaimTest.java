package io.github.kigsmtua.milau.storage.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariDataSource;
import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.job.StateChange;
import io.github.kigsmtua.milau.core.storage.ClaimRequest;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.JobVersionConflictException;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.testing.MutableClock;
import io.github.kigsmtua.milau.testing.TestJobs;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Many claimers on virtual threads, spread over several nodes that each have their own connection
 * pool, against one PostgreSQL: no job is ever claimed twice while it is leased.
 */
class PostgresConcurrentClaimTest {

    private static final PostgresTestDatabase DATABASE = PostgresTestDatabase.POSTGRES_16;
    private static final String QUEUE = "concurrency";
    private static final Duration TIMEOUT = Duration.ofSeconds(120);
    private static final int NODES = 4;
    private static final int POOL_SIZE = 8;

    private final MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
    private final List<HikariDataSource> pools = new ArrayList<>();
    private final List<JobStorage> nodes = new ArrayList<>();
    private String schema;

    /** Starts {@value #NODES} nodes on one schema, each with its own pool. */
    @BeforeEach
    void startNodes() {
        schema = PostgresTestDatabase.newSchemaName();
        for (int node = 0; node < NODES; node++) {
            String poolName = "milau-node-" + node;
            HikariDataSource pool = DATABASE.newPool(POOL_SIZE, config -> config.setPoolName(poolName));
            pools.add(pool);
            nodes.add(PostgresJobStorage.builder(pool).schema(schema).clock(clock).build());
        }
    }

    @AfterEach
    void stopNodes() throws SQLException {
        pools.forEach(HikariDataSource::close);
        DATABASE.dropSchema(schema);
    }

    /** Hundreds of claimers, far more than the pools have connections, share out every job once. */
    @Test
    void manyClaimersOnSeveralNodesNeverTakeTheSameJob() {
        int jobCount = 2_000;
        createJobs(jobCount);
        Map<JobId, String> owners = new ConcurrentHashMap<>();
        var duplicates = new ConcurrentLinkedQueue<String>();

        runConcurrently(256, claimer -> {
            JobStorage node = nodes.get(claimer % NODES);
            String owner = "claimer-" + claimer;
            List<Job> batch;
            do {
                int limit = ThreadLocalRandom.current().nextInt(1, 11);
                batch = node.claim(new ClaimRequest(QUEUE, owner, limit, Duration.ofMinutes(5)));
                for (Job job : batch) {
                    String previous = owners.putIfAbsent(job.id(), owner);
                    if (previous != null) {
                        duplicates.add(job.id() + " claimed by " + previous + " and " + owner);
                    }
                }
            } while (!batch.isEmpty());
        });

        assertThat(duplicates).as("jobs claimed twice").isEmpty();
        assertThat(owners).hasSize(jobCount);
        assertThat(nodes.getFirst().findByState(JobState.PROCESSING, PageRequest.first(1)).total())
                .isEqualTo(jobCount);
        owners.forEach((id, owner) -> {
            Job stored = nodes.getFirst().find(id).orElseThrow();
            assertThat(stored.lease().owner()).isEqualTo(owner);
            assertThat(stored.attempt()).isEqualTo(1);
        });
    }

    /** Round after round, every expired lease is retaken by exactly one claimer, fencing the last. */
    @Test
    void everyExpiredLeaseIsRetakenExactlyOncePerRound() {
        int jobCount = 500;
        int rounds = 3;
        Duration lease = Duration.ofSeconds(30);
        createJobs(jobCount);
        Map<JobId, Job> previousClaims = Map.of();

        for (int round = 1; round <= rounds; round++) {
            Map<JobId, Job> claims = new ConcurrentHashMap<>();
            var duplicates = new ConcurrentLinkedQueue<JobId>();
            int currentRound = round;
            runConcurrently(64, claimer -> {
                JobStorage node = nodes.get(claimer % NODES);
                String owner = "round-" + currentRound + "-claimer-" + claimer;
                List<Job> batch;
                do {
                    batch = node.claim(new ClaimRequest(QUEUE, owner, 7, lease));
                    batch.forEach(job -> {
                        if (claims.putIfAbsent(job.id(), job) != null) {
                            duplicates.add(job.id());
                        }
                    });
                } while (!batch.isEmpty());
            });

            assertThat(duplicates).as("round %d: jobs claimed twice", round).isEmpty();
            assertThat(claims).as("round %d", round).hasSize(jobCount);
            assertThat(claims.values()).allSatisfy(job -> assertThat(job.attempt()).isEqualTo(currentRound));
            for (Job stale : previousClaims.values()) {
                assertThatThrownBy(() -> nodes.getLast().complete(stale))
                        .isInstanceOf(JobVersionConflictException.class);
            }
            previousClaims = claims;
            clock.advance(lease);
        }
    }

    /**
     * Workers claim, work and complete while time moves on and leases run out under them. For every
     * job, each claim starts no earlier than the lease of the claim before it expired, and the job
     * succeeds exactly once.
     */
    @Test
    void leasesOfOneJobNeverOverlapWhileTimeMovesOn() throws Exception {
        int jobCount = 200;
        Duration lease = Duration.ofMillis(20);
        createJobs(jobCount);
        var claims = new ConcurrentLinkedQueue<Job>();
        var succeeded = new AtomicInteger();
        var fenced = new AtomicInteger();
        var stop = new AtomicBoolean();

        try (ExecutorService ticker = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> ticking = ticker.submit(() -> {
                while (!stop.get()) {
                    Thread.sleep(1);
                    clock.advance(Duration.ofMillis(1));
                }
                return null;
            });
            try {
                runConcurrently(48, worker -> {
                    JobStorage node = nodes.get(worker % NODES);
                    String owner = "worker-" + worker;
                    while (succeeded.get() < jobCount) {
                        List<Job> batch = node.claim(new ClaimRequest(QUEUE, owner, 3, lease));
                        claims.addAll(batch);
                        if (batch.isEmpty()) {
                            Thread.sleep(1);
                        }
                        for (Job job : batch) {
                            Thread.sleep(ThreadLocalRandom.current().nextInt(0, 30));
                            try {
                                node.complete(job);
                                succeeded.incrementAndGet();
                            } catch (JobVersionConflictException e) {
                                fenced.incrementAndGet();
                            }
                        }
                    }
                });
            } finally {
                stop.set(true);
                ticking.get(10, TimeUnit.SECONDS);
            }
        }

        assertThat(succeeded).hasValue(jobCount);
        assertThat(claims.size()).as("some leases ran out and were retaken").isGreaterThan(jobCount);
        assertThat(fenced).as("every retaken claim fenced off one earlier holder")
                .hasValue(claims.size() - jobCount);
        Map<JobId, List<Job>> claimsByJob = claims.stream().collect(Collectors.groupingBy(Job::id));
        claimsByJob.forEach((id, jobClaims) -> {
            List<Job> ordered = jobClaims.stream().sorted(Comparator.comparing(Job::attempt)).toList();
            for (int i = 1; i < ordered.size(); i++) {
                Job earlier = ordered.get(i - 1);
                Job later = ordered.get(i);
                assertThat(claimedAt(later))
                        .as("job %s attempt %d claimed while attempt %d still held its lease",
                                id, later.attempt(), earlier.attempt())
                        .isAfterOrEqualTo(earlier.lease().expiresAt());
            }
            Job stored = nodes.getFirst().find(id).orElseThrow();
            assertThat(stored.state()).isEqualTo(JobState.SUCCEEDED);
            assertThat(stored.attempt()).isEqualTo(ordered.size());
        });
        assertThat(claimsByJob).hasSize(jobCount);
    }

    private void createJobs(int count) {
        JobStorage node = nodes.getFirst();
        for (int i = 0; i < count; i++) {
            node.create(TestJobs.enqueued(QUEUE, clock));
        }
    }

    private static Instant claimedAt(Job job) {
        return ((StateChange.Processing) job.current()).at();
    }

    /** Starts {@code tasks} tasks on virtual threads at the same moment and waits for all of them. */
    private static void runConcurrently(int tasks, IndexedTask task) {
        var start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = new ArrayList<Future<?>>(tasks);
            for (int i = 0; i < tasks; i++) {
                int index = i;
                futures.add(executor.submit(() -> {
                    start.await();
                    task.run(index);
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                try {
                    future.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
                } catch (ExecutionException e) {
                    throw new AssertionError("a concurrent task failed", e.getCause());
                } catch (InterruptedException | TimeoutException e) {
                    throw new AssertionError("concurrent tasks did not finish in " + TIMEOUT, e);
                }
            }
        }
    }

    @FunctionalInterface
    private interface IndexedTask {
        void run(int index) throws Exception;
    }
}
