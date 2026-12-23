package io.github.kigsmtua.milau.core.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.client.JobClient;
import io.github.kigsmtua.milau.core.client.JobContext;
import io.github.kigsmtua.milau.core.client.JobHandler;
import io.github.kigsmtua.milau.core.client.JobHandlerRegistry;
import io.github.kigsmtua.milau.core.client.JobRequest;
import io.github.kigsmtua.milau.core.client.JobType;
import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobConstraints;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobLogLevel;
import io.github.kigsmtua.milau.core.job.JobLogLine;
import io.github.kigsmtua.milau.core.job.JobProgress;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.lambda.UnsupportedJobLambdaException;
import io.github.kigsmtua.milau.core.storage.ClaimRequest;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import io.github.kigsmtua.milau.testing.TestJobs;
import io.github.kigsmtua.milau.testing.server.FaultyJobStorage;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** What jobs log and report, from the job to storage. */
class JobOutputTest {

    @JobType("test.output")
    record Output() implements JobRequest {
    }

    /** Lambda jobs that take the context as a parameter, or find it themselves. */
    public static class Importer {

        public void run(String file, JobContext context) {
            context.logger().info("importing {}", file);
            context.progress(1, 4);
        }

        public static void runStatic() {
            JobContext context = JobContext.current().orElseThrow();
            context.logger().warn("static");
            context.progress(50);
        }
    }

    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    private final InMemoryJobStorage storage = new InMemoryJobStorage();
    private final JobClient client = new JobClient(storage);
    private final List<BackgroundJobServer> servers = new ArrayList<>();
    private final CountDownLatch release = new CountDownLatch(1);

    @AfterEach
    void closeServers() {
        release.countDown();
        servers.forEach(BackgroundJobServer::close);
    }

    @Test
    void aHandlersLogAndProgressAreStoredWhenItSucceeds() {
        start(storage, (_, context) -> {
            context.logger().info("one");
            context.logger().error("two");
            context.progress(3, 7);
        });

        JobId id = client.enqueue(new Output());
        awaitState(id, JobState.SUCCEEDED);

        // Stored before the outcome, so no waiting here.
        assertThat(storage.findLog(id, 0, 10)).extracting(JobLogLine::sequence, JobLogLine::attempt,
                JobLogLine::level, JobLogLine::message).containsExactly(
                org.assertj.core.groups.Tuple.tuple(1L, 1, JobLogLevel.INFO, "one"),
                org.assertj.core.groups.Tuple.tuple(2L, 1, JobLogLevel.ERROR, "two"));
        assertThat(progress(id)).isEqualTo("3/7 by attempt 1");
    }

    @Test
    void outputIsStoredWhileTheJobRuns() {
        start(storage, (_, context) -> {
            context.logger().info("started");
            context.progress(10);
            release.await();
        });

        JobId id = client.enqueue(new Output());

        await(() -> storage.findProgress(id).isPresent());
        assertThat(messages(storage, id)).containsExactly("started");
        assertThat(storage.find(id).orElseThrow().state()).isEqualTo(JobState.PROCESSING);
    }

    @Test
    void aFailedAttemptsOutputIsKeptAndTheNextAttemptAddsToIt() {
        start(storage, (_, context) -> {
            context.logger().info("attempt {}", context.attempt());
            context.progress(context.attempt(), 2);
            if (context.attempt() == 1) {
                throw new IllegalStateException("boom");
            }
        });

        JobId id = client.enqueue(new Output());
        awaitState(id, JobState.SUCCEEDED);

        assertThat(messages(storage, id)).containsExactly("attempt 1", "attempt 2");
        assertThat(storage.findLog(id, 0, 10)).extracting(JobLogLine::attempt).containsExactly(1, 2);
        assertThat(progress(id)).isEqualTo("2/2 by attempt 2");
    }

    @Test
    void lambdaJobsGetTheContextAsAParameterOrFromTheThread() {
        start(storage, (_, _) -> { });
        String file = "customers.csv";
        Importer importer = new Importer();

        JobId parameter = client.enqueue(() -> importer.run(file, null));
        JobId service = client.<Importer>enqueue(i -> i.run(file, null));
        JobId current = client.enqueue(Importer::runStatic);

        for (JobId id : List.of(parameter, service)) {
            awaitState(id, JobState.SUCCEEDED);
            assertThat(messages(storage, id)).containsExactly("importing customers.csv");
            assertThat(progress(id)).isEqualTo("1/4 by attempt 1");
        }
        awaitState(current, JobState.SUCCEEDED);
        assertThat(messages(storage, current)).containsExactly("static");
        assertThat(progress(current)).isEqualTo("50/100 by attempt 1");
    }

    @Test
    void aLambdaJobCannotStoreAContext() {
        Importer importer = new Importer();
        JobContext context = JobContext.of(TestJobs.enqueued("default", Clock.systemUTC()));

        assertThatThrownBy(() -> client.enqueue(() -> importer.run("a", context)))
                .isInstanceOf(UnsupportedJobLambdaException.class)
                .hasMessageContaining("pass null, and the server supplies it");
    }

    @Test
    void threadsAJobStartsCanWriteThroughTheContextUntilTheJobEnds() {
        var leaked = new AtomicReference<JobContext>();
        start(storage, (_, context) -> {
            Thread.ofVirtual().start(() -> context.logger().info("from another thread")).join();
            leaked.set(context);
        });

        JobId id = client.enqueue(new Output());
        awaitState(id, JobState.SUCCEEDED);
        leaked.get().logger().info("too late");
        leaked.get().progress(1, 1);

        servers.forEach(BackgroundJobServer::close);
        assertThat(messages(storage, id)).containsExactly("from another thread");
        assertThat(storage.findProgress(id)).isEmpty();
    }

    @Test
    void storageThatIsDownDelaysTheOutputAndNeverFailsTheJob() {
        var faulty = new FaultyJobStorage(storage);
        var logged = new CountDownLatch(1);
        start(faulty, (_, context) -> {
            faulty.down();
            context.logger().info("while down");
            context.progress(1, 2);
            logged.countDown();
            release.await();
        });

        JobId id = client.enqueue(new Output());
        awaitUninterruptibly(logged);
        sleep(JobOutputBuffer.STORE_INTERVAL.multipliedBy(2)); // at least one failed try
        assertThat(messages(storage, id)).isEmpty();
        faulty.up();

        await(() -> storage.findProgress(id).isPresent());
        assertThat(messages(storage, id)).containsExactly("while down");
        release.countDown();
        awaitState(id, JobState.SUCCEEDED);
    }

    @Test
    void aFloodOfLinesIsBoundedAndSaysHowManyWereDropped() {
        Job job = claimed();
        var faulty = new FaultyJobStorage(storage);
        faulty.down();
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var output = new JobOutputBuffer(faulty, job, Clock.systemUTC(), executor);
            int written = JobOutputBuffer.CAPACITY + 500;
            for (int i = 1; i <= written; i++) {
                output.log(JobLogLevel.INFO, "line " + i);
            }
            output.close(); // fails and keeps the lines
            assertThat(storage.findLog(job.id(), 0, 1)).isEmpty();
            faulty.up();
            output.finish();

            List<JobLogLine> stored = storage.findLog(job.id(), 0, PageRequest.MAX_LIMIT);
            assertThat(stored).hasSize(JobConstraints.MAX_LOG_LINES);
            assertThat(stored.getFirst().message()).contains("500 earlier log lines were dropped");
            assertThat(stored.get(1).message()).isEqualTo("line 501");
            assertThat(stored.getLast().message()).isEqualTo("line " + written);
        }
    }

    private Job claimed() {
        storage.create(TestJobs.enqueued("default", Clock.systemUTC()));
        return storage.claim(new ClaimRequest("default", "test", 1, Duration.ofMinutes(1))).getFirst();
    }

    private void start(JobStorage serverStorage, JobHandler<Output> handler) {
        var handlers = JobHandlerRegistry.builder().register(Output.class, handler).build();
        servers.add(BackgroundJobServer.builder(serverStorage, handlers)
                .workerCount(4)
                .pollInterval(Duration.ofMillis(20))
                .shutdownTimeout(Duration.ofSeconds(5))
                .retryFilter(RetryFilter.exponential(Duration.ofMillis(10), Duration.ofMillis(10)))
                .build()
                .start());
    }

    private String progress(JobId id) {
        JobProgress progress = storage.findProgress(id).orElseThrow();
        return progress.done() + "/" + progress.total() + " by attempt " + progress.attempt();
    }

    private static List<String> messages(JobStorage storage, JobId id) {
        return storage.findLog(id, 0, PageRequest.MAX_LIMIT).stream().map(JobLogLine::message).toList();
    }

    private void awaitState(JobId id, JobState state) {
        await(() -> storage.find(id).orElseThrow().state() == state);
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime() - deadline).as("condition not met within " + TIMEOUT).isNegative();
            sleep(Duration.ofMillis(10));
        }
    }

    private static void awaitUninterruptibly(CountDownLatch latch) {
        try {
            assertThat(latch.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }
}
