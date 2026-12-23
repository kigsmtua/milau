package io.github.kigsmtua.milau.core.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.client.JobContext;
import io.github.kigsmtua.milau.core.client.JobHandler;
import io.github.kigsmtua.milau.core.client.JobHandlerRegistry;
import io.github.kigsmtua.milau.core.client.JobRequest;
import io.github.kigsmtua.milau.core.client.JobType;
import io.github.kigsmtua.milau.core.client.Recurring;
import io.github.kigsmtua.milau.core.client.RecurringDeclarations;
import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobFailure;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobLogLine;
import io.github.kigsmtua.milau.core.job.JobProgress;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.recurring.MissedRunPolicy;
import io.github.kigsmtua.milau.core.recurring.RecurringJob;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import io.github.kigsmtua.milau.core.storage.ClaimRequest;
import io.github.kigsmtua.milau.core.storage.JobStorageException;
import io.github.kigsmtua.milau.core.storage.Page;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.core.storage.RecurringJobStorage;
import io.github.kigsmtua.milau.core.storage.RecurringRun;
import io.github.kigsmtua.milau.core.storage.ScheduledRuns;
import io.github.kigsmtua.milau.core.storage.ServerInfo;
import io.github.kigsmtua.milau.core.storage.ServerStatus;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import io.github.kigsmtua.milau.testing.MutableClock;
import io.github.kigsmtua.milau.testing.server.FaultyJobStorage;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class RecurringJobServerTest {

    @JobType("test.tick")
    record Tick() implements JobRequest {}

    /** Every slot a tick ran for. */
    private static final ConcurrentLinkedQueue<String> TICKS = new ConcurrentLinkedQueue<>();

    @Recurring(id = "tick", interval = "PT10S")
    static final class TickHandler implements JobHandler<Tick> {
        @Override
        public void handle(Tick request, JobContext context) {
            TICKS.add(context.metadata().get(RecurringJobDefinition.SLOT_METADATA));
        }
    }

    private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");
    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    private final MutableClock clock = new MutableClock(START);
    private final InMemoryJobStorage storage = new InMemoryJobStorage(clock);
    private final List<BackgroundJobServer> servers = new ArrayList<>();

    @AfterEach
    void closeServers() {
        servers.forEach(BackgroundJobServer::close);
        TICKS.clear();
    }

    @Test
    void aServerRegistersItsRecurringJobsWhenItStartsAndTheMasterRunsThem() {
        BackgroundJobServer server = start();

        RecurringJob tick = storage.findRecurringJob("tick").orElseThrow();
        assertThat(tick.nextRunAt()).isEqualTo(START.plusSeconds(10));
        assertThat(server.isMaster()).isTrue();

        clock.advance(Duration.ofSeconds(10));
        await(() -> TICKS.size() == 1);
        clock.advance(Duration.ofSeconds(10));
        await(() -> TICKS.size() == 2);

        assertThat(TICKS).containsExactly(START.plusSeconds(10).toString(), START.plusSeconds(20).toString());
        await(() -> storage.findByState(JobState.SUCCEEDED, PageRequest.first(10)).total() == 2);
    }

    @Test
    void restartingAServerDoesNotChangeItsRecurringJobs() {
        start().close();
        RecurringJob registered = storage.findRecurringJob("tick").orElseThrow();
        clock.advance(Duration.ofSeconds(3));

        start();

        assertThat(storage.findRecurringJob("tick")).contains(registered);
    }

    @Test
    void manyServersMakeExactlyOneRunPerSlot() throws InterruptedException {
        for (int i = 0; i < 4; i++) {
            start();
        }

        // Each step moves the clock past the master lease, so mastership moves between servers and
        // several may believe they are the master at once.
        for (int step = 0; step < 30; step++) {
            clock.advance(Duration.ofSeconds(5));
            TimeUnit.MILLISECONDS.sleep(40);
        }
        Instant end = clock.instant();
        await(() -> !storage.findRecurringJob("tick").orElseThrow().nextRunAt().isBefore(end));
        await(() -> storage.findByState(JobState.SUCCEEDED, PageRequest.first(1)).total() == 15);

        List<Job> runs = storage.findByState(JobState.SUCCEEDED, PageRequest.first(100)).items();
        assertThat(runs).extracting(run -> run.metadata().get(RecurringJobDefinition.SLOT_METADATA))
                .doesNotHaveDuplicates()
                .hasSize(15);
        assertThat(TICKS).hasSize(15).doesNotHaveDuplicates();
    }

    @Test
    void recurringHandlersNeedARecurringJobStorage() {
        JobHandlerRegistry handlers = JobHandlerRegistry.builder().register(Tick.class, new TickHandler()).build();

        assertThatThrownBy(() -> BackgroundJobServer.builder(new FaultyJobStorage(storage), handlers).build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tick")
                .hasMessageContaining("RecurringJobStorage");
    }

    @Test
    void aServerRegistersTheRecurringJobsAddedToItsBuilderAndRunsThem() throws NoSuchMethodException {
        RecurringJobDefinition reportJob = RecurringDeclarations.ofMethod(Reports.class,
                Reports.class.getMethod("rebuild"), new JacksonJsonMapper()).orElseThrow();
        var reports = new Reports();
        BackgroundJobServer server = BackgroundJobServer.builder(storage)
                .recurringJobs(List.of(reportJob))
                .jobActivator(type -> reports)
                .pollInterval(Duration.ofMillis(20))
                .heartbeatInterval(Duration.ofMillis(100))
                .leaseDuration(Duration.ofHours(1))
                .missedRunThreshold(Duration.ofHours(1))
                .clock(clock)
                .build();
        servers.add(server.start());

        assertThat(storage.findRecurringJob("reports.rebuild")).map(RecurringJob::definition).contains(reportJob);
        clock.advance(Duration.ofSeconds(10));
        await(() -> reports.runs.get() == 1);
    }

    @Test
    void recurringJobIdsMustBeUniqueAcrossHandlersAndTheBuilder() {
        JobHandlerRegistry handlers = JobHandlerRegistry.builder().register(Tick.class, new TickHandler()).build();
        RecurringJobDefinition tickAgain = everyMinute("tick", "test.other");

        assertThatThrownBy(() -> BackgroundJobServer.builder(storage, handlers)
                        .recurringJobs(List.of(tickAgain))
                        .build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("recurring job id tick is declared twice");
    }

    @Test
    void recurringJobsAddedToTheBuilderNeedARecurringJobStorage() {
        RecurringJobDefinition tick = everyMinute("tick", "test.tick");

        assertThatThrownBy(() -> BackgroundJobServer.builder(new FaultyJobStorage(storage))
                        .recurringJobs(List.of(tick)).build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tick")
                .hasMessageContaining("RecurringJobStorage");
    }

    @Test
    void recurringJobsAddedToABuiltServerAreRegisteredWhenItStarts() {
        RecurringJobDefinition added = everyMinute("added", "test.added");
        BackgroundJobServer server = BackgroundJobServer.builder(storage)
                .pollInterval(Duration.ofMillis(20))
                .heartbeatInterval(Duration.ofMillis(100))
                .clock(clock)
                .build();
        servers.add(server);

        server.addRecurringJobs(List.of(added));
        server.start();

        assertThat(storage.findRecurringJob("added")).map(RecurringJob::definition).contains(added);
        assertThatThrownBy(() -> server.addRecurringJobs(List.of(everyMinute("late", "test.late"))))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void recurringJobsAddedToABuiltServerMustHaveUniqueIds() {
        JobHandlerRegistry handlers = JobHandlerRegistry.builder().register(Tick.class, new TickHandler()).build();
        BackgroundJobServer server = BackgroundJobServer.builder(storage, handlers)
                .recurringJobs(List.of(everyMinute("built", "test.built")))
                .build();
        servers.add(server);

        assertThatThrownBy(() -> server.addRecurringJobs(List.of(everyMinute("tick", "test.other"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("recurring job id tick is declared twice");
        assertThatThrownBy(() -> server.addRecurringJobs(List.of(everyMinute("built", "test.other"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("recurring job id built is declared twice");
        assertThatThrownBy(() -> server.addRecurringJobs(
                        List.of(everyMinute("twin", "test.a"), everyMinute("twin", "test.b"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("recurring job id twin is declared twice");
    }

    @Test
    void recurringJobsAddedToABuiltServerNeedARecurringJobStorage() {
        BackgroundJobServer server = BackgroundJobServer.builder(new FaultyJobStorage(storage)).build();
        servers.add(server);

        assertThatThrownBy(() -> server.addRecurringJobs(List.of(everyMinute("tick", "test.tick"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tick")
                .hasMessageContaining("RecurringJobStorage");
    }

    private static RecurringJobDefinition everyMinute(String id, String type) {
        return new RecurringJobDefinition(id, Schedule.every(Duration.ofMinutes(1)), type, "default", type, "{}",
                List.of(), Map.of(), 3, MissedRunPolicy.RUN_ONCE);
    }

    /** A bean-like service with a recurring method. */
    public static final class Reports {
        final AtomicInteger runs = new AtomicInteger();

        @Recurring(id = "reports.rebuild", interval = "PT10S")
        public void rebuild() {
            runs.incrementAndGet();
        }
    }

    @Test
    void aRecurringJobThatCannotBeRegisteredAtStartIsRegisteredOnceStorageIsBack() {
        var faulty = new FaultyRecurringStorage(storage);
        faulty.down = true;
        BackgroundJobServer server = BackgroundJobServer.builder(faulty,
                        JobHandlerRegistry.builder().register(Tick.class, new TickHandler()).build())
                .pollInterval(Duration.ofMillis(20))
                .heartbeatInterval(Duration.ofMillis(100))
                .clock(clock)
                .build();
        servers.add(server.start());
        assertThat(storage.findRecurringJob("tick")).isEmpty();

        faulty.down = false;

        await(() -> storage.findRecurringJob("tick").isPresent());
    }

    @Test
    void theDefaultMissedRunThresholdOutlastsAMasterTakeover() {
        BackgroundJobServer server = BackgroundJobServer.builder(storage,
                        JobHandlerRegistry.builder().register(Tick.class, new TickHandler()).build())
                .pollInterval(Duration.ofMillis(20))
                .heartbeatInterval(Duration.ofMillis(100))
                .serverTimeout(Duration.ofMinutes(2))
                .leaseDuration(Duration.ofHours(1))
                .clock(clock)
                .build();
        servers.add(server.start());
        await(server::isMaster);

        // 90 seconds late is past one minute but within a takeover, so every slot is late, not missed.
        clock.advance(Duration.ofSeconds(90));

        await(() -> TICKS.size() == 9);
        assertThat(TICKS).containsExactlyInAnyOrderElementsOf(IntStream.rangeClosed(1, 9)
                .mapToObj(i -> START.plusSeconds(10L * i).toString()).toList());
    }

    @Test
    void anExplicitMissedRunThresholdMustOutlastAMasterTakeover() {
        // Takeover: serverTimeout 2 min (four heartbeats) + heartbeat 30 s + poll 1 s.
        BackgroundJobServer.Builder builder = BackgroundJobServer.builder(storage,
                        JobHandlerRegistry.builder().register(Tick.class, new TickHandler()).build())
                .heartbeatInterval(Duration.ofSeconds(30));

        assertThatThrownBy(() -> builder.missedRunThreshold(Duration.ofMinutes(2)).build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("PT2M ")
                .hasMessageContaining("PT2M31S");
        assertThatThrownBy(() -> builder.missedRunThreshold(Duration.ofSeconds(151)).build())
                .isInstanceOf(IllegalArgumentException.class);
        servers.add(builder.missedRunThreshold(Duration.ofSeconds(152)).build());
    }

    private BackgroundJobServer start() {
        BackgroundJobServer server = BackgroundJobServer.builder(storage,
                        JobHandlerRegistry.builder().register(Tick.class, new TickHandler()).build())
                .pollInterval(Duration.ofMillis(20))
                .heartbeatInterval(Duration.ofMillis(100))
                // The tests move the clock fast: keep leases and the missed-run threshold out of play.
                .leaseDuration(Duration.ofHours(1))
                .missedRunThreshold(Duration.ofHours(1))
                .clock(clock)
                .build();
        servers.add(server);
        return server.start();
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() - deadline > 0) {
                throw new AssertionError("condition not met within " + TIMEOUT);
            }
            try {
                TimeUnit.MILLISECONDS.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }

    /** A recurring job storage that fails every call while it is down. */
    private static final class FaultyRecurringStorage implements RecurringJobStorage {

        private final RecurringJobStorage delegate;
        private volatile boolean down;

        FaultyRecurringStorage(RecurringJobStorage delegate) {
            this.delegate = delegate;
        }

        private <T> T call(Supplier<T> operation) {
            if (down) {
                throw new JobStorageException("storage is down");
            }
            return operation.get();
        }

        @Override
        public RecurringJob saveRecurringJob(RecurringJobDefinition definition) {
            return call(() -> delegate.saveRecurringJob(definition));
        }

        @Override
        public Optional<RecurringJob> findRecurringJob(String id) {
            return call(() -> delegate.findRecurringJob(id));
        }

        @Override
        public Page<RecurringJob> findRecurringJobs(PageRequest page) {
            return call(() -> delegate.findRecurringJobs(page));
        }

        @Override
        public List<RecurringJob> findDueRecurringJobs(Instant dueBy, int limit) {
            return call(() -> delegate.findDueRecurringJobs(dueBy, limit));
        }

        @Override
        public ScheduledRuns scheduleRecurringRuns(RecurringJob recurringJob, List<RecurringRun> runs, Instant nextRunAt) {
            return call(() -> delegate.scheduleRecurringRuns(recurringJob, runs, nextRunAt));
        }

        @Override
        public boolean deleteRecurringJob(String id) {
            return call(() -> delegate.deleteRecurringJob(id));
        }

        @Override
        public Job create(Job job) {
            return call(() -> delegate.create(job));
        }

        @Override
        public List<Job> createAll(List<Job> jobs) {
            return call(() -> delegate.createAll(jobs));
        }

        @Override
        public List<Job> claim(ClaimRequest request) {
            return call(() -> delegate.claim(request));
        }

        @Override
        public Job renewLease(Job job, Duration leaseDuration) {
            return call(() -> delegate.renewLease(job, leaseDuration));
        }

        @Override
        public Job complete(Job job) {
            return call(() -> delegate.complete(job));
        }

        @Override
        public Job fail(Job job, JobFailure failure) {
            return call(() -> delegate.fail(job, failure));
        }

        @Override
        public Job reschedule(Job job, Instant scheduledAt, String reason) {
            return call(() -> delegate.reschedule(job, scheduledAt, reason));
        }

        @Override
        public Job enqueue(Job job, String reason) {
            return call(() -> delegate.enqueue(job, reason));
        }

        @Override
        public Job release(Job job, String reason) {
            return call(() -> delegate.release(job, reason));
        }

        @Override
        public Job delete(Job job, String reason) {
            return call(() -> delegate.delete(job, reason));
        }

        @Override
        public Optional<Job> find(JobId id) {
            return call(() -> delegate.find(id));
        }

        @Override
        public Page<Job> findByState(JobState state, PageRequest page) {
            return call(() -> delegate.findByState(state, page));
        }

        @Override
        public List<Job> findExpiredLeases(int limit) {
            return call(() -> delegate.findExpiredLeases(limit));
        }

        @Override
        public int purge(JobState state, Duration olderThan, int limit) {
            return call(() -> delegate.purge(state, olderThan, limit));
        }

        @Override
        public void appendLog(JobId id, List<JobLogLine> lines) {
            call(() -> {
                delegate.appendLog(id, lines);
                return null;
            });
        }

        @Override
        public List<JobLogLine> findLog(JobId id, long afterSequence, int limit) {
            return call(() -> delegate.findLog(id, afterSequence, limit));
        }

        @Override
        public void saveProgress(JobId id, JobProgress progress) {
            call(() -> {
                delegate.saveProgress(id, progress);
                return null;
            });
        }

        @Override
        public Optional<JobProgress> findProgress(JobId id) {
            return call(() -> delegate.findProgress(id));
        }

        @Override
        public ServerStatus heartbeat(ServerInfo server) {
            return call(() -> delegate.heartbeat(server));
        }

        @Override
        public List<ServerStatus> findServers() {
            return call(delegate::findServers);
        }

        @Override
        public boolean removeServer(String serverId) {
            return call(() -> delegate.removeServer(serverId));
        }

        @Override
        public int removeServersSilentFor(Duration timeout) {
            return call(() -> delegate.removeServersSilentFor(timeout));
        }

        @Override
        public boolean acquireMaster(String serverId, Duration leaseDuration) {
            return call(() -> delegate.acquireMaster(serverId, leaseDuration));
        }

        @Override
        public void releaseMaster(String serverId) {
            call(() -> {
                delegate.releaseMaster(serverId);
                return null;
            });
        }
    }
}
