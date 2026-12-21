package io.github.kigsmtua.milau.core.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kigsmtua.milau.core.client.JobClient;
import io.github.kigsmtua.milau.core.client.JobHandlerRegistry;
import io.github.kigsmtua.milau.core.client.JobOptions;
import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import io.github.kigsmtua.milau.testing.server.ChaosJob;
import io.github.kigsmtua.milau.testing.server.ChaosJobHandler;
import io.github.kigsmtua.milau.testing.server.ExecutionJournal;
import io.github.kigsmtua.milau.testing.server.ExecutionJournal.Execution;
import io.github.kigsmtua.milau.testing.server.FaultyJobStorage;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Chaos on the in-memory storage, with every server in this JVM: servers are killed mid-job and
 * replaced, half of them are cut off from storage while the rest carry on, and storage goes away
 * for everyone, each for longer than a lease, while several servers run the same queue. No job may
 * be lost, and no job may run on two servers at once.
 *
 * <p>A killed server is cut off from storage for good and its running handlers freeze, recording
 * nothing more, as a process killed with {@code kill -9} would. The PostgreSQL chaos test kills
 * real processes.
 */
@Tag("chaos")
class InMemoryChaosTest {

    private static final int SERVERS = 4;
    private static final int WORKERS = 16;
    private static final int KILLS = 6;
    /**
     * Jobs are created in rounds while the chaos lasts, below what even half the servers can run, so
     * the queue stays short and a job whose lease expired is taken over at once.
     */
    private static final int JOBS_PER_ROUND = 4;
    private static final Duration ROUND = Duration.ofMillis(250);
    private static final Duration LEASE = Duration.ofSeconds(1);
    private static final Duration OUTAGE = Duration.ofMillis(1500);
    private static final Duration DEADLINE = Duration.ofMinutes(2);

    /** One server and the storage connection that can be cut. */
    private record Node(String name, FaultyJobStorage storage, ChaosJobHandler handler, BackgroundJobServer server,
            AtomicBoolean killed) {

        void kill() {
            killed.set(true);
            storage.down();
        }

        boolean isKilled() {
            return killed.get();
        }
    }

    private final InMemoryJobStorage storage = new InMemoryJobStorage();
    private final List<Node> nodes = new ArrayList<>();
    private ExecutionJournal journal;

    @Test
    void noJobIsLostOrRunTwiceAtOnceWhileServersDieAndStorageGoesAway(@TempDir Path dir) throws Exception {
        long seed = System.nanoTime();
        System.out.println("InMemoryChaosTest seed " + seed);
        var random = new Random(seed);
        Path journalFile = dir.resolve("journal.tsv");
        journal = new ExecutionJournal(journalFile);
        try {
            for (int i = 0; i < SERVERS; i++) {
                startNode();
            }
            var client = new JobClient(storage);
            List<JobId> ids = new CopyOnWriteArrayList<>();
            var producing = new AtomicBoolean(true);
            Thread producer = Thread.ofVirtual().name("chaos-producer").start(() -> {
                var durations = new Random(seed + 1);
                while (producing.get()) {
                    for (int i = 0; i < JOBS_PER_ROUND; i++) {
                        // Most jobs outlive a lease, so their leases must be renewed while they run.
                        ids.add(client.enqueue(new ChaosJob(300 + durations.nextInt(2200)),
                                JobOptions.defaults().withMaxRetries(100)));
                    }
                    try {
                        Thread.sleep(ROUND);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            });

            Thread.sleep(1000);
            for (int kill = 0; kill < KILLS; kill++) {
                Thread.sleep(400 + random.nextInt(400));
                List<Node> alive = nodes.stream().filter(node -> !node.isKilled()).toList();
                alive.get(random.nextInt(alive.size())).kill();
                startNode();
                if (kill == 1 || kill == KILLS - 1) {
                    partition(random);
                }
                if (kill == KILLS / 2) {
                    storageRestart();
                }
            }

            producing.set(false);
            producer.join();
            awaitAllSucceeded(ids);

            List<Execution> executions = ExecutionJournal.read(List.of(journalFile));
            assertThat(ExecutionJournal.overlaps(executions)).as("jobs that ran twice at once").isEmpty();
            Set<JobId> completed = executions.stream()
                    .filter(execution -> "ok".equals(execution.outcome()))
                    .map(Execution::jobId)
                    .collect(Collectors.toSet());
            assertThat(completed).as("jobs that ran to the end").containsExactlyInAnyOrderElementsOf(ids);
            assertThat(executions.size()).as("attempts, more than jobs because of the chaos").isGreaterThan(ids.size());
        } finally {
            nodes.forEach(node -> node.handler().thaw());
            nodes.forEach(node -> node.server().close());
            journal.close();
        }
    }

    private void startNode() {
        String name = "node-" + nodes.size();
        var faulty = new FaultyJobStorage(storage);
        var killed = new AtomicBoolean();
        var handler = new ChaosJobHandler(journal, name, killed::get);
        BackgroundJobServer server = BackgroundJobServer.builder(faulty,
                        JobHandlerRegistry.builder().register(ChaosJob.class, handler).build())
                .name(name)
                .workerCount(WORKERS)
                .pollInterval(Duration.ofMillis(50))
                .leaseDuration(LEASE)
                .heartbeatInterval(Duration.ofMillis(200))
                .shutdownTimeout(Duration.ofSeconds(1))
                .retryFilter(RetryFilter.exponential(Duration.ofMillis(20), Duration.ofMillis(200)))
                .build()
                .start();
        nodes.add(new Node(name, faulty, handler, server, killed));
    }

    /**
     * Cuts half the live servers off from storage for longer than a lease while the others keep
     * claiming, so the others take over the jobs the cut-off servers are still running.
     */
    private void partition(Random random) throws InterruptedException {
        List<Node> alive = new ArrayList<>(nodes.stream().filter(node -> !node.isKilled()).toList());
        Collections.shuffle(alive, random);
        List<Node> cutOff = alive.subList(0, alive.size() / 2);
        cutOff.forEach(node -> node.storage().down());
        Thread.sleep(OUTAGE);
        cutOff.stream().filter(node -> !node.isKilled()).forEach(node -> node.storage().up());
    }

    /** Takes storage away from every live server for longer than a lease, then brings it back. */
    private void storageRestart() throws InterruptedException {
        List<Node> alive = nodes.stream().filter(node -> !node.isKilled()).toList();
        alive.forEach(node -> node.storage().down());
        Thread.sleep(OUTAGE);
        alive.stream().filter(node -> !node.isKilled()).forEach(node -> node.storage().up());
    }

    private void awaitAllSucceeded(List<JobId> ids) throws InterruptedException {
        long deadline = System.nanoTime() + DEADLINE.toNanos();
        while (storage.findByState(JobState.SUCCEEDED, PageRequest.first(1)).total() < ids.size()) {
            if (System.nanoTime() - deadline > 0) {
                Map<JobState, Long> counts = new EnumMap<>(JobState.class);
                for (JobId id : ids) {
                    counts.merge(storage.find(id).map(Job::state).orElseThrow(), 1L, Long::sum);
                }
                throw new AssertionError("not every job succeeded within " + DEADLINE + ": " + counts);
            }
            Thread.sleep(50);
        }
    }
}
