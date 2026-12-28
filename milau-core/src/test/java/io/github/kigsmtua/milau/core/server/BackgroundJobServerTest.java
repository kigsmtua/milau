package io.github.kigsmtua.milau.core.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.client.JobClient;
import io.github.kigsmtua.milau.core.client.JobContext;
import io.github.kigsmtua.milau.core.client.JobHandler;
import io.github.kigsmtua.milau.core.client.JobHandlerRegistry;
import io.github.kigsmtua.milau.core.client.JobOptions;
import io.github.kigsmtua.milau.core.client.JobRequest;
import io.github.kigsmtua.milau.core.client.JobType;
import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobDescriptor;
import io.github.kigsmtua.milau.core.job.JobFailure;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.job.StateChange;
import io.github.kigsmtua.milau.core.storage.ClaimRequest;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.ServerInfo;
import io.github.kigsmtua.milau.core.storage.ServerStatus;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import io.github.kigsmtua.milau.testing.MutableClock;
import io.github.kigsmtua.milau.testing.TestJobs;
import io.github.kigsmtua.milau.testing.server.FaultyJobStorage;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class BackgroundJobServerTest {

    @JobType("test.work")
    record Work(String key, long millis, int failures) implements JobRequest {

        static Work quick(String key) {
            return new Work(key, 0, 0);
        }
    }

    @JobType("test.unhandled")
    record Unhandled() implements JobRequest {}

    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    private final InMemoryJobStorage storage = new InMemoryJobStorage();
    private final JobClient client = new JobClient(storage);
    private final List<BackgroundJobServer> servers = new ArrayList<>();

    /** How many times each key's job ran. */
    private final Map<String, AtomicInteger> runs = new ConcurrentHashMap<>();

    @AfterEach
    void closeServers() {
        servers.forEach(BackgroundJobServer::close);
    }

    // ---------------------------------------------------------------- running jobs

    @Test
    void runsEnqueuedJobsToSucceeded() {
        start(server(storage, work()));
        List<JobId> ids = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            ids.add(client.enqueue(Work.quick("job-" + i)));
        }

        awaitState(ids, JobState.SUCCEEDED);

        for (JobId id : ids) {
            Job job = storage.find(id).orElseThrow();
            assertThat(job.attempt()).isEqualTo(1);
            assertThat(job.lease()).isNull();
        }
        assertThat(runs.values()).allSatisfy(count -> assertThat(count).hasValue(1));
    }

    @Test
    void handlersReadTheirJobFromTheContext() {
        var seen = new AtomicReference<JobContext>();
        var current = new AtomicReference<JobContext>();
        start(server(storage, (Work request, JobContext context) -> {
            seen.set(context);
            current.set(JobContext.current().orElseThrow());
        }));

        JobId id = client.enqueue(Work.quick("context"),
                JobOptions.defaults().withLabels("tenant:acme").withMetadata("trace", "abc").withMaxRetries(4));
        awaitState(List.of(id), JobState.SUCCEEDED);

        assertThat(current.get()).isEqualTo(seen.get());
        assertThat(seen.get().jobId()).isEqualTo(id);
        assertThat(seen.get().attempt()).isEqualTo(1);
        assertThat(seen.get().labels()).containsExactly("tenant:acme");
        assertThat(seen.get().metadata()).containsEntry("trace", "abc");
        assertThat(seen.get().maxRetries()).isEqualTo(4);
        assertThat(JobContext.current()).as("unbound outside a job").isEmpty();
    }

    @Test
    void neverRunsMoreJobsAtOnceThanItHasWorkers() {
        var active = new AtomicInteger();
        var peak = new AtomicInteger();
        start(server(storage, (Work request, JobContext context) -> {
            peak.accumulateAndGet(active.incrementAndGet(), Math::max);
            Thread.sleep(50);
            active.decrementAndGet();
        }).workerCount(3));
        List<JobId> ids = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            ids.add(client.enqueue(Work.quick("job-" + i)));
        }

        awaitState(ids, JobState.SUCCEEDED);

        assertThat(peak).hasValue(3);
    }

    @Test
    void claimsOnlyFromItsOwnQueues() {
        start(server(storage, work()).queues("a", "b"));

        JobId a = client.enqueue(Work.quick("a"), JobOptions.defaults().withQueue("a"));
        JobId b = client.enqueue(Work.quick("b"), JobOptions.defaults().withQueue("b"));
        JobId c = client.enqueue(Work.quick("c"), JobOptions.defaults().withQueue("c"));

        awaitState(List.of(a, b), JobState.SUCCEEDED);
        assertThat(storage.find(c).orElseThrow().state()).isEqualTo(JobState.ENQUEUED);
    }

    @Test
    void runsAScheduledJobOnceItIsDue() {
        start(server(storage, work()));

        JobId id = client.schedule(Instant.now().plusMillis(300), Work.quick("later"));

        assertThat(storage.find(id).orElseThrow().state()).isEqualTo(JobState.SCHEDULED);
        awaitState(List.of(id), JobState.SUCCEEDED);
    }

    // ---------------------------------------------------------------- failures and retries

    @Test
    void retriesAFailedJobWithBackOffUntilItSucceeds() {
        start(server(storage, work()));

        JobId id = client.enqueue(new Work("flaky", 0, 2), JobOptions.defaults().withMaxRetries(5));
        awaitState(List.of(id), JobState.SUCCEEDED);

        Job job = storage.find(id).orElseThrow();
        assertThat(job.attempt()).isEqualTo(3);
        List<StateChange.Scheduled> retries = job.history().stream()
                .filter(StateChange.Scheduled.class::isInstance)
                .map(StateChange.Scheduled.class::cast)
                .toList();
        assertThat(retries).hasSize(2);
        assertThat(retries.getFirst().reason())
                .isEqualTo("retry after attempt 1 failed: java.lang.IllegalStateException: failure 1 of flaky");
        assertThat(retries.getFirst().scheduledAt()).isAfterOrEqualTo(retries.getFirst().at());
    }

    @Test
    void failsAJobForGoodAfterItsLastRetryWithTheErrorRecorded() {
        start(server(storage, work()));

        JobId id = client.enqueue(new Work("broken", 0, 100), JobOptions.defaults().withMaxRetries(2));
        awaitState(List.of(id), JobState.FAILED);

        Job job = storage.find(id).orElseThrow();
        assertThat(job.attempt()).isEqualTo(3);
        var failed = (StateChange.Failed) job.current();
        assertThat(failed.failure().type()).isEqualTo(IllegalStateException.class.getName());
        assertThat(failed.failure().message()).isEqualTo("failure 3 of broken");
        assertThat(failed.failure().details()).contains("BackgroundJobServerTest");
        assertThat(runs.get("broken")).hasValue(3);
    }

    @Test
    void withoutRetriesTheFirstFailureIsFinal() {
        start(server(storage, work()).withoutRetries());

        JobId id = client.enqueue(new Work("once", 0, 1));
        awaitState(List.of(id), JobState.FAILED);

        assertThat(storage.find(id).orElseThrow().attempt()).isEqualTo(1);
    }

    @Test
    void aJobWithoutAHandlerFails() {
        start(server(storage, work()).withoutRetries());

        JobId id = client.enqueue(new Unhandled());
        awaitState(List.of(id), JobState.FAILED);

        var failed = (StateChange.Failed) storage.find(id).orElseThrow().current();
        assertThat(failed.failure().message()).isEqualTo("no handler is registered for job type test.unhandled");
    }

    @Test
    void filtersRunAroundEveryJobAndCanDecideAboutFailures() {
        var events = new ConcurrentLinkedQueue<String>();
        JobFilter recorder = new JobFilter() {
            @Override
            public void beforeRun(Job job) {
                events.add("before attempt " + JobContext.current().orElseThrow().attempt());
            }

            @Override
            public void afterRun(Job job, Throwable failure) {
                events.add("after " + (failure == null ? "success" : failure.getMessage()));
            }

            @Override
            public FailureDecision onFailure(Job job, Throwable failure, FailureDecision decision) {
                events.add("decide " + decision.getClass().getSimpleName());
                return FailureDecision.retryAfter(Duration.ZERO);
            }
        };
        start(server(storage, work()).withoutRetries().filter(recorder));

        JobId id = client.enqueue(new Work("filtered", 0, 1), JobOptions.defaults().withMaxRetries(0));
        awaitState(List.of(id), JobState.SUCCEEDED);

        assertThat(events).containsExactly(
                "before attempt 1", "after failure 1 of filtered", "decide Fail",
                "before attempt 2", "after success");
    }

    @Test
    void aFilterThatThrowsBeforeTheJobFailsTheAttemptWithoutRunningIt() {
        JobFilter veto = new JobFilter() {
            @Override
            public void beforeRun(Job job) {
                throw new IllegalArgumentException("vetoed");
            }
        };
        start(server(storage, work()).withoutRetries().filter(veto));

        JobId id = client.enqueue(Work.quick("vetoed"));
        awaitState(List.of(id), JobState.FAILED);

        assertThat(runs).doesNotContainKey("vetoed");
        var failed = (StateChange.Failed) storage.find(id).orElseThrow().current();
        assertThat(failed.failure().message()).isEqualTo("vetoed");
    }

    // ---------------------------------------------------------------- leases

    @Test
    void renewsTheLeaseOfAJobThatRunsLongerThanTheLease() {
        start(server(storage, work()).leaseDuration(Duration.ofMillis(300)));
        start(server(storage, work()).leaseDuration(Duration.ofMillis(300)));

        JobId id = client.enqueue(new Work("long", 1500, 0));
        awaitState(List.of(id), JobState.SUCCEEDED);

        assertThat(storage.find(id).orElseThrow().attempt()).isEqualTo(1);
        assertThat(runs.get("long")).hasValue(1);
    }

    @Test
    void aJobTakenAwayWhileRunningIsInterruptedAndNothingIsStored() throws Exception {
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        start(server(storage, blocking(started, interrupted)).leaseDuration(Duration.ofMillis(300)));

        JobId id = client.enqueue(Work.quick("cancelled"));
        assertThat(started.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        storage.delete(storage.find(id).orElseThrow(), "cancelled by a person");

        assertThat(interrupted.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        await(() -> servers.getFirst().runningJobCount() == 0);
        assertThat(storage.find(id).orElseThrow().state()).isEqualTo(JobState.DELETED);
    }

    @Test
    void aJobIsStoppedBeforeItsLeaseExpiresWhenStorageIsUnreachable() throws Exception {
        var faulty = new FaultyJobStorage(storage);
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var interruptedAt = new AtomicReference<Instant>();
        var leaseAtInterrupt = new AtomicReference<Instant>();
        AtomicReference<JobId> id = new AtomicReference<>();
        start(server(faulty, (Work request, JobContext context) -> {
            if (context.attempt() > 1) {
                return;
            }
            started.countDown();
            try {
                Thread.sleep(TIMEOUT);
            } catch (InterruptedException e) {
                interruptedAt.set(Instant.now());
                leaseAtInterrupt.set(storage.find(id.get()).orElseThrow().lease().expiresAt());
                interrupted.countDown();
                throw e;
            }
        }).leaseDuration(Duration.ofMillis(500)));

        id.set(client.enqueue(Work.quick("partitioned")));
        assertThat(started.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        faulty.down();

        assertThat(interrupted.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        assertThat(interruptedAt.get()).as("stopped while the lease was still valid").isBefore(leaseAtInterrupt.get());
        faulty.up();
        awaitState(List.of(id.get()), JobState.SUCCEEDED);
        assertThat(storage.find(id.get()).orElseThrow().attempt()).isEqualTo(2);
    }

    // ---------------------------------------------------------------- shutdown

    @Test
    void closeWaitsForRunningJobsToFinish() throws Exception {
        var started = new CountDownLatch(1);
        BackgroundJobServer server = start(server(storage, (Work request, JobContext context) -> {
            started.countDown();
            Thread.sleep(300);
        }));
        JobId id = client.enqueue(Work.quick("finish-me"));
        assertThat(started.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();

        server.close();

        assertThat(storage.find(id).orElseThrow().state()).isEqualTo(JobState.SUCCEEDED);
        assertThat(storage.findServers()).isEmpty();
    }

    @Test
    void aCloseDuringAnotherThreadsCloseReturnsOnlyOnceThatShutdownIsComplete() throws Exception {
        var started = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        BackgroundJobServer server = start(server(storage, (Work request, JobContext context) -> {
            started.countDown();
            finish.await();
        }));
        JobId id = client.enqueue(Work.quick("finish-later"));
        assertThat(started.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();

        var seenOnReturn = new ConcurrentLinkedQueue<String>();
        Runnable closer = () -> {
            server.close();
            seenOnReturn.add(storage.find(id).orElseThrow().state() + " servers=" + storage.findServers().size());
        };
        Thread first = Thread.ofVirtual().start(closer);
        Thread second = Thread.ofVirtual().start(closer);
        await(() -> isBlockedOrDone(first) && isBlockedOrDone(second));
        finish.countDown();
        first.join(TIMEOUT);
        second.join(TIMEOUT);

        assertThat(seenOnReturn).containsExactly("SUCCEEDED servers=0", "SUCCEEDED servers=0");
    }

    private static boolean isBlockedOrDone(Thread thread) {
        Thread.State state = thread.getState();
        return state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING
                || state == Thread.State.TERMINATED;
    }

    @Test
    void closeInterruptsJobsStillRunningAfterTheTimeoutAndReleasesTheirLeases() throws Exception {
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        BackgroundJobServer server = start(server(storage, blocking(started, interrupted))
                .shutdownTimeout(Duration.ofMillis(100)));
        JobId id = client.enqueue(Work.quick("release-me"));
        assertThat(started.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();

        server.close();

        assertThat(interrupted.getCount()).isZero();
        Job job = storage.find(id).orElseThrow();
        assertThat(job.state()).isEqualTo(JobState.ENQUEUED);
        assertThat(((StateChange.Enqueued) job.current()).reason())
                .isEqualTo("server " + server.info().id() + " shut down");
        assertThat(job.attempt()).as("the interrupted run does not use up an attempt").isZero();
        assertThat(storage.acquireMaster("next-server", Duration.ofSeconds(5))).as("master released").isTrue();
    }

    @Test
    void aJobReleasedAtShutdownKeepsAllItsRetries() throws Exception {
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        BackgroundJobServer first = start(server(storage, blocking(started, interrupted))
                .shutdownTimeout(Duration.ofMillis(100)));
        JobId id = client.enqueue(Work.quick("released"), JobOptions.defaults().withMaxRetries(1));
        assertThat(started.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        first.close();
        assertThat(storage.find(id).orElseThrow().attempt()).isZero();

        var attempts = new ConcurrentLinkedQueue<Integer>();
        start(server(storage, (Work request, JobContext context) -> {
            attempts.add(context.attempt());
            if (attempts.size() == 1) {
                throw new IllegalStateException("first failure after the release");
            }
        }));

        awaitState(List.of(id), JobState.SUCCEEDED);
        assertThat(attempts).containsExactly(1, 2);
        Job job = storage.find(id).orElseThrow();
        assertThat(job.attempt()).isEqualTo(2);
        assertThat(job.history()).extracting(StateChange::state).containsExactly(JobState.ENQUEUED,
                JobState.PROCESSING, JobState.ENQUEUED, JobState.PROCESSING, JobState.SCHEDULED,
                JobState.ENQUEUED, JobState.PROCESSING, JobState.SUCCEEDED);
    }

    @Test
    void aReleasedJobWhoseLastAttemptIsLostToACrashStillFails() throws Exception {
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        BackgroundJobServer first = start(server(storage, blocking(started, interrupted))
                .queues("elsewhere")
                .shutdownTimeout(Duration.ofMillis(100)));
        JobId id = client.enqueue(Work.quick("crashes"),
                JobOptions.defaults().withQueue("elsewhere").withMaxRetries(0));
        assertThat(started.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        first.close();
        // Its only attempt, after the release, is taken by a server that dies.
        assertThat(storage.claim(new ClaimRequest("elsewhere", "dead", 1, Duration.ofMillis(10))))
                .extracting(Job::attempt).containsExactly(1);
        Thread.sleep(20);

        start(server(storage, work()).queues("elsewhere"));

        awaitState(List.of(id), JobState.FAILED);
        assertThat(runs).doesNotContainKey("crashes");
        assertThat(((StateChange.Failed) storage.find(id).orElseThrow().current()).failure().type())
                .isEqualTo(BackgroundJobServer.LEASE_EXPIRED_FAILURE);
    }

    @Test
    void aServerStartsOnceAndClosesQuietlyMoreThanOnce() {
        BackgroundJobServer server = start(server(storage, work()));

        assertThatThrownBy(server::start).isInstanceOf(IllegalStateException.class);
        server.close();
        server.close();
        server(storage, work()).build().close();
    }

    // ---------------------------------------------------------------- servers, master and maintenance

    @Test
    void serversAnnounceThemselvesAndElectOneMaster() {
        for (int i = 0; i < 3; i++) {
            start(server(storage, work()).name("node-" + i).workerCount(2));
        }

        assertThat(storage.findServers()).extracting(status -> status.server().name())
                .containsExactlyInAnyOrder("node-0", "node-1", "node-2");
        await(() -> servers.stream().filter(BackgroundJobServer::isMaster).count() == 1);

        BackgroundJobServer master = servers.stream().filter(BackgroundJobServer::isMaster).findFirst().orElseThrow();
        master.close();
        await(() -> servers.stream().filter(server -> server != master && server.isMaster()).count() == 1);
        assertThat(storage.findServers()).extracting(ServerStatus::id).doesNotContain(master.info().id());
    }

    @Test
    void theMasterForgetsSilentServers() {
        storage.heartbeat(new ServerInfo("crashed", "crashed", List.of("default"), 1));
        start(server(storage, work()).serverTimeout(Duration.ofMillis(300)));

        await(() -> storage.findServers().stream().noneMatch(status -> status.id().equals("crashed")));
    }

    @Test
    void theMasterRecoversJobsWhoseServerStopped() throws Exception {
        JobId orphan = client.enqueue(Work.quick("orphan"), JobOptions.defaults().withQueue("unserved"));
        JobId lastTry = client.enqueue(Work.quick("last"),
                JobOptions.defaults().withQueue("unserved").withMaxRetries(0));
        storage.claim(new ClaimRequest("unserved", "dead-server", 10, Duration.ofMillis(50)));
        Thread.sleep(100);

        start(server(storage, work()));

        awaitState(List.of(orphan), JobState.ENQUEUED);
        Job recovered = storage.find(orphan).orElseThrow();
        assertThat(((StateChange.Enqueued) recovered.current()).reason())
                .isEqualTo("lease expired: attempt 1 on server dead-server stopped before it finished");
        assertThat(recovered.attempt()).isEqualTo(1);
        awaitState(List.of(lastTry), JobState.FAILED);
        var failed = (StateChange.Failed) storage.find(lastTry).orElseThrow().current();
        assertThat(failed.failure().type()).isEqualTo(BackgroundJobServer.LEASE_EXPIRED_FAILURE);
    }

    @Test
    void aJobWhoseAttemptsWereUsedUpByCrashedServersFailsWithoutRunning() throws Exception {
        start(server(storage, work()).heartbeatInterval(Duration.ofMinutes(1)));
        Job job = storage.create(Job.enqueued(new JobDescriptor(JobId.newId(), "test.work", "elsewhere", "crashes",
                "{\"key\":\"crashes\",\"millis\":0,\"failures\":0}", List.of(), Map.of(), 1, Instant.now())));
        // Two attempts by servers that died, for a job allowed one retry.
        storage.claim(new ClaimRequest("elsewhere", "dead-1", 1, Duration.ofMillis(10)));
        Thread.sleep(20);
        storage.claim(new ClaimRequest("elsewhere", "dead-2", 1, Duration.ofMillis(10)));
        Thread.sleep(20);
        start(server(storage, work()).queues("elsewhere").heartbeatInterval(Duration.ofMinutes(1)));

        awaitState(List.of(job.id()), JobState.FAILED);

        Job failed = storage.find(job.id()).orElseThrow();
        assertThat(failed.attempt()).isEqualTo(3);
        assertThat(runs).doesNotContainKey("crashes");
        assertThat(((StateChange.Failed) failed.current()).failure().type())
                .isEqualTo(BackgroundJobServer.LEASE_EXPIRED_FAILURE);
    }

    @Test
    void theMasterDeletesOldSucceededAndDeletedJobsAndKeepsFailedOnes() {
        var clock = new MutableClock(Instant.parse("2026-12-21T10:00:00Z"));
        var timed = new InMemoryJobStorage(clock);
        timed.create(TestJobs.enqueued("done", clock));
        timed.create(TestJobs.enqueued("done", clock));
        List<Job> claimed = timed.claim(new ClaimRequest("done", "worker", 2, Duration.ofMinutes(1)));
        Job succeeded = timed.complete(claimed.get(0));
        Job failed = timed.fail(claimed.get(1), new JobFailure("E", "", ""));
        Job deleted = timed.delete(timed.create(TestJobs.enqueued("kept", clock)), "not needed");
        clock.advance(Duration.ofHours(2));
        timed.create(TestJobs.enqueued("done", clock));
        Job recent = timed.complete(
                timed.claim(new ClaimRequest("done", "worker", 1, Duration.ofMinutes(1))).getFirst());
        Job recentlyDeleted = timed.delete(timed.create(TestJobs.enqueued("kept", clock)), "not needed");

        start(server(timed, work()).succeededRetention(Duration.ofHours(1)).deletedRetention(Duration.ofHours(1)));

        await(() -> timed.find(succeeded.id()).isEmpty() && timed.find(deleted.id()).isEmpty());
        assertThat(timed.find(failed.id())).isPresent();
        assertThat(timed.find(recent.id())).isPresent();
        assertThat(timed.find(recentlyDeleted.id())).isPresent();
    }

    // ---------------------------------------------------------------- helpers

    /** A server with short intervals, so tests run fast. */
    private BackgroundJobServer.Builder server(JobStorage on, JobHandler<Work> handler) {
        return BackgroundJobServer.builder(on, JobHandlerRegistry.builder().register(Work.class, handler).build())
                .workerCount(4)
                .pollInterval(Duration.ofMillis(20))
                .leaseDuration(Duration.ofSeconds(2))
                .heartbeatInterval(Duration.ofMillis(100))
                .shutdownTimeout(Duration.ofSeconds(5))
                .retryFilter(RetryFilter.exponential(Duration.ofMillis(10), Duration.ofMillis(50)));
    }

    private BackgroundJobServer start(BackgroundJobServer.Builder builder) {
        BackgroundJobServer server = builder.build().start();
        servers.add(server);
        return server;
    }

    // ---------------------------------------------------------------- pausing and counting

    @Test
    void aPausedServerFinishesItsJobsButClaimsNoMoreUntilResumed() {
        var release = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        BackgroundJobServer server = server(storage, (Work request, JobContext context) -> {
            if (request.key().equals("running")) {
                started.countDown();
                release.await();
            }
        }).build();
        servers.add(server);
        assertThat(server.state()).isEqualTo(ServerState.NEW);
        server.start();
        JobId running = client.enqueue(Work.quick("running"));
        await(() -> started.getCount() == 0);

        server.pause();
        assertThat(server.isPaused()).isTrue();
        assertThat(server.state()).isEqualTo(ServerState.RUNNING);
        // A claim that began before the pause may still take jobs; let it end.
        pause(Duration.ofMillis(300));
        JobId waiting = client.enqueue(Work.quick("waiting"));
        release.countDown();
        awaitState(List.of(running), JobState.SUCCEEDED);
        pause(Duration.ofMillis(500));
        assertThat(storage.find(waiting).orElseThrow().state()).isEqualTo(JobState.ENQUEUED);

        server.resume();
        assertThat(server.isPaused()).isFalse();
        awaitState(List.of(waiting), JobState.SUCCEEDED);

        server.close();
        assertThat(server.state()).isEqualTo(ServerState.STOPPED);
    }

    @Test
    void countsWhatItsAttemptsLedTo() {
        BackgroundJobServer server = server(storage, work())
                .retryFilter(RetryFilter.exponential(Duration.ofMillis(10), Duration.ofMillis(10)))
                .build();
        servers.add(server);
        assertThat(server.statistics()).isEqualTo(new ServerStatistics(0, 0, 0));
        server.start();

        client.enqueue(Work.quick("fine"));
        client.enqueue(new Work("fails once", 0, 1));
        client.enqueue(new Work("always fails", 0, 100), JobOptions.defaults().withMaxRetries(2));

        await(() -> server.statistics().equals(new ServerStatistics(2, 3, 1)));
    }

    private static void pause(Duration time) {
        try {
            Thread.sleep(time);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    /** Runs for {@code millis}, then fails on its first {@code failures} attempts. */
    private JobHandler<Work> work() {
        return (request, context) -> {
            runs.computeIfAbsent(request.key(), key -> new AtomicInteger()).incrementAndGet();
            Thread.sleep(request.millis());
            if (context.attempt() <= request.failures()) {
                throw new IllegalStateException("failure " + context.attempt() + " of " + request.key());
            }
        };
    }

    /** Blocks until interrupted. */
    private static JobHandler<Work> blocking(CountDownLatch started, CountDownLatch interrupted) {
        return (request, context) -> {
            started.countDown();
            try {
                Thread.sleep(TIMEOUT);
            } catch (InterruptedException e) {
                interrupted.countDown();
                throw e;
            }
        };
    }

    private void awaitState(List<JobId> ids, JobState state) {
        await(() -> ids.stream().allMatch(id -> storage.find(id).orElseThrow().state() == state));
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() - deadline > 0) {
                throw new AssertionError("condition not met within " + TIMEOUT);
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }
}
