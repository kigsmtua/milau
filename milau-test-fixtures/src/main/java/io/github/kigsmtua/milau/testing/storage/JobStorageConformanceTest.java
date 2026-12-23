package io.github.kigsmtua.milau.testing.storage;

import static io.github.kigsmtua.milau.core.job.JobState.DELETED;
import static io.github.kigsmtua.milau.core.job.JobState.ENQUEUED;
import static io.github.kigsmtua.milau.core.job.JobState.FAILED;
import static io.github.kigsmtua.milau.core.job.JobState.PROCESSING;
import static io.github.kigsmtua.milau.core.job.JobState.SCHEDULED;
import static io.github.kigsmtua.milau.core.job.JobState.SUCCEEDED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.job.IllegalJobStateTransitionException;
import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobConstraints;
import io.github.kigsmtua.milau.core.job.JobFailure;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobLogLevel;
import io.github.kigsmtua.milau.core.job.JobLogLine;
import io.github.kigsmtua.milau.core.job.JobProgress;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.job.Lease;
import io.github.kigsmtua.milau.core.job.StateChange;
import io.github.kigsmtua.milau.core.storage.ClaimRequest;
import io.github.kigsmtua.milau.core.storage.JobAlreadyExistsException;
import io.github.kigsmtua.milau.core.storage.JobNotFoundException;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.JobVersionConflictException;
import io.github.kigsmtua.milau.core.storage.Page;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.core.storage.ServerInfo;
import io.github.kigsmtua.milau.core.storage.ServerStatus;
import io.github.kigsmtua.milau.testing.MutableClock;
import io.github.kigsmtua.milau.testing.TestJobs;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The executable contract of {@link JobStorage}. A storage provider proves it conforms by extending
 * this class and implementing {@link #createStorage(Clock)}:
 *
 * <pre>{@code
 * class PostgresJobStorageConformanceTest extends JobStorageConformanceTest {
 *     protected JobStorage createStorage(Clock clock) {
 *         return PostgresJobStorage.builder(dataSource).schema(freshSchema()).clock(clock).build();
 *     }
 * }
 * }</pre>
 *
 * <p>Each test gets a new, empty storage driven by a {@link MutableClock} that starts at
 * {@link #START}, so tests can move time to make scheduled jobs due and leases expire. The
 * concurrency tests run claimers on virtual threads.
 */
public abstract class JobStorageConformanceTest {

    /** The time every test starts at. */
    protected static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

    /** The queue most tests use. */
    protected static final String QUEUE = "conformance";

    /** The lease duration most tests use. */
    protected static final Duration LEASE = Duration.ofSeconds(30);

    private static final Duration CONCURRENT_TEST_TIMEOUT = Duration.ofSeconds(60);
    private static final JobFailure FAILURE = new JobFailure("java.lang.IllegalStateException", "boom", "");

    /** The clock the storage under test runs on. */
    protected final MutableClock clock = new MutableClock(START);

    /** The storage under test, new for each test. */
    protected JobStorage storage;

    /** Subclasses implement {@link #createStorage(Clock)}. */
    protected JobStorageConformanceTest() {
    }

    /**
     * Creates a new, empty storage for one test.
     *
     * @param clock the clock the storage must take all its time from
     * @return the storage under test
     */
    protected abstract JobStorage createStorage(Clock clock);

    /**
     * Releases a storage after its test. The default does nothing.
     *
     * @param storage the storage {@link #createStorage(Clock)} made
     * @throws Exception if the storage cannot be released
     */
    protected void destroyStorage(JobStorage storage) throws Exception {
    }

    /** Creates the storage for the next test. */
    @BeforeEach
    protected final void createStorageUnderTest() {
        storage = createStorage(clock);
    }

    /**
     * Releases the storage after a test.
     *
     * @throws Exception if {@link #destroyStorage(JobStorage)} fails
     */
    @AfterEach
    protected final void destroyStorageUnderTest() throws Exception {
        destroyStorage(storage);
    }

    // ---------------------------------------------------------------- create and find

    /** A new ENQUEUED job is stored at version 1 and found unchanged. */
    @Test
    public void createStoresANewEnqueuedJobAtVersionOne() {
        Job job = TestJobs.enqueued(QUEUE, clock);

        Job stored = storage.create(job);

        assertThat(stored).isEqualTo(job.withVersion(1));
        assertThat(storage.find(job.id())).contains(stored);
    }

    /** A new SCHEDULED job keeps its due time. */
    @Test
    public void createStoresANewScheduledJob() {
        Instant due = START.plusSeconds(60);
        Job stored = storage.create(TestJobs.scheduled(QUEUE, clock, due));

        Job found = storage.find(stored.id()).orElseThrow();
        assertThat(found.state()).isEqualTo(SCHEDULED);
        assertThat(found.readyAt()).contains(due);
        assertThat(found).isEqualTo(stored);
    }

    /** Every descriptor field survives the round trip through storage. */
    @Test
    public void createKeepsEveryDescriptorField() {
        Job job = TestJobs.enqueued(QUEUE, clock);

        storage.create(job);

        assertThat(storage.find(job.id()).orElseThrow().descriptor()).isEqualTo(job.descriptor());
    }

    /** Creating a second job with a taken id fails. */
    @Test
    public void createRefusesADuplicateId() {
        Job job = TestJobs.enqueued(QUEUE, clock);
        storage.create(job);

        assertThatThrownBy(() -> storage.create(job)).isInstanceOf(JobAlreadyExistsException.class);
    }

    /** Only a new job (version 0, one state change) can be created. */
    @Test
    public void createRefusesAJobThatIsNotNew() {
        Job stored = TestJobs.enqueued(QUEUE, clock).withVersion(1);
        Job moved = TestJobs.enqueued(QUEUE, clock).delete(START, "test");

        assertThatThrownBy(() -> storage.create(stored)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.create(moved)).isInstanceOf(IllegalArgumentException.class);
        assertThat(storage.find(stored.id())).isEmpty();
        assertThat(storage.find(moved.id())).isEmpty();
    }

    /** Finding an unknown id returns empty. */
    @Test
    public void findReturnsEmptyForAnUnknownId() {
        assertThat(storage.find(JobId.newId(clock))).isEmpty();
    }

    // ---------------------------------------------------------------- bulk create

    /** A batch is stored at version 1, in the order given, and every job is found. */
    @Test
    public void createAllStoresEveryJobAtVersionOne() {
        List<Job> jobs = new ArrayList<>();
        for (int i = 0; i < 1_200; i++) {
            jobs.add(i % 2 == 0
                    ? TestJobs.enqueued(QUEUE, clock)
                    : TestJobs.scheduled(QUEUE, clock, START.plusSeconds(i)));
        }

        List<Job> stored = storage.createAll(jobs);

        assertThat(stored).containsExactlyElementsOf(jobs.stream().map(job -> job.withVersion(1)).toList());
        for (Job job : stored) {
            assertThat(storage.find(job.id())).contains(job);
        }
        assertThat(storage.findByState(ENQUEUED, PageRequest.first(1)).total()).isEqualTo(600);
        assertThat(storage.findByState(SCHEDULED, PageRequest.first(1)).total()).isEqualTo(600);
    }

    /** An empty batch stores nothing. */
    @Test
    public void createAllOfNothingStoresNothing() {
        assertThat(storage.createAll(List.of())).isEmpty();
    }

    /** A batch holding a taken id stores none of its jobs. */
    @Test
    public void createAllStoresNothingWhenAnIdIsTaken() {
        Job existing = storage.create(TestJobs.enqueued(QUEUE, clock));
        Job fresh = TestJobs.enqueued(QUEUE, clock);
        Job duplicate = Job.enqueued(existing.descriptor());

        assertThatThrownBy(() -> storage.createAll(List.of(fresh, duplicate)))
                .isInstanceOf(JobAlreadyExistsException.class);

        assertThat(storage.find(fresh.id())).isEmpty();
        assertThat(storage.find(existing.id())).contains(existing);
    }

    /** A batch holding one id twice, or a job that is not new, stores none of its jobs. */
    @Test
    public void createAllRefusesABatchWithARepeatedIdOrAJobThatIsNotNew() {
        Job fresh = TestJobs.enqueued(QUEUE, clock);
        Job repeated = TestJobs.enqueued(QUEUE, clock);
        Job notNew = TestJobs.enqueued(QUEUE, clock).withVersion(1);

        assertThatThrownBy(() -> storage.createAll(List.of(fresh, repeated, repeated)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.createAll(List.of(fresh, notNew)))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(storage.find(fresh.id())).isEmpty();
        assertThat(storage.find(repeated.id())).isEmpty();
    }

    // ---------------------------------------------------------------- claim

    /** A claim moves an ENQUEUED job to PROCESSING under the claimer's lease and counts an attempt. */
    @Test
    public void claimMovesAnEnqueuedJobToProcessingUnderANewLease() {
        Job created = storage.create(TestJobs.enqueued(QUEUE, clock));
        clock.advance(Duration.ofSeconds(5));

        Job claimed = claimOne("worker-1");

        Instant now = START.plusSeconds(5);
        assertThat(claimed.id()).isEqualTo(created.id());
        assertThat(claimed.state()).isEqualTo(PROCESSING);
        assertThat(claimed.lease()).isEqualTo(new Lease("worker-1", now.plus(LEASE)));
        assertThat(claimed.attempt()).isEqualTo(1);
        assertThat(claimed.version()).isEqualTo(2);
        assertThat(states(claimed)).containsExactly(ENQUEUED, PROCESSING);
        assertThat(claimed.current()).isEqualTo(new StateChange.Processing(now, "worker-1", 1));
        assertThat(storage.find(created.id())).contains(claimed);
    }

    /** A claim on an empty queue returns nothing. */
    @Test
    public void claimReturnsNothingWhenNoJobIsClaimable() {
        assertThat(storage.claim(claimRequest("worker-1", 10))).isEmpty();
    }

    /** A claim takes at most its limit. */
    @Test
    public void claimTakesAtMostTheLimit() {
        createEnqueued(5);

        assertThat(storage.claim(claimRequest("worker-1", 3))).hasSize(3);
        assertThat(storage.claim(claimRequest("worker-2", 3))).hasSize(2);
        assertThat(storage.claim(claimRequest("worker-3", 3))).isEmpty();
    }

    /** A claim takes jobs only from its own queue. */
    @Test
    public void claimTakesJobsOnlyFromTheRequestedQueue() {
        Job other = storage.create(TestJobs.enqueued("other-queue", clock));
        Job mine = storage.create(TestJobs.enqueued(QUEUE, clock));

        List<Job> claimed = storage.claim(claimRequest("worker-1", 10));

        assertThat(ids(claimed)).containsExactly(mine.id());
        assertThat(storage.find(other.id()).orElseThrow().state()).isEqualTo(ENQUEUED);
    }

    /** Claims take jobs in the order they became ready. */
    @Test
    public void claimTakesJobsInTheOrderTheyBecameReady() {
        Job first = storage.create(TestJobs.enqueued(QUEUE, clock));
        clock.advance(Duration.ofSeconds(1));
        Job second = storage.create(TestJobs.enqueued(QUEUE, clock));
        clock.advance(Duration.ofSeconds(1));
        Job third = storage.create(TestJobs.enqueued(QUEUE, clock));

        List<Job> claimed = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            claimed.add(claimOne("worker-" + i));
        }

        assertThat(ids(claimed)).containsExactly(first.id(), second.id(), third.id());
    }

    /** A due SCHEDULED job is ordered by its due time, not its creation time. */
    @Test
    public void claimOrdersADueScheduledJobByItsDueTime() {
        Job scheduled = storage.create(TestJobs.scheduled(QUEUE, clock, START.plusSeconds(10)));
        clock.advance(Duration.ofSeconds(20));
        Job enqueued = storage.create(TestJobs.enqueued(QUEUE, clock));

        List<Job> claimed = storage.claim(claimRequest("worker-1", 10));

        assertThat(ids(claimed)).containsExactly(scheduled.id(), enqueued.id());
    }

    /** A SCHEDULED job is claimable from its due time, and the history records why it became ready. */
    @Test
    public void claimLeavesAScheduledJobUntilItIsDue() {
        Instant due = START.plusSeconds(60);
        Job scheduled = storage.create(TestJobs.scheduled(QUEUE, clock, due));

        clock.set(due.minusMillis(1));
        assertThat(storage.claim(claimRequest("worker-1", 10))).isEmpty();

        clock.set(due);
        Job claimed = claimOne("worker-1");
        assertThat(claimed.id()).isEqualTo(scheduled.id());
        assertThat(states(claimed)).containsExactly(SCHEDULED, ENQUEUED, PROCESSING);
        assertThat(claimed.history().get(1).at()).isEqualTo(due);
        assertThat(claimed.attempt()).isEqualTo(1);
    }

    /** No claim takes a job while its lease is valid. */
    @Test
    public void claimLeavesAJobAloneWhileItsLeaseIsValid() {
        storage.create(TestJobs.enqueued(QUEUE, clock));
        Job claimed = claimOne("worker-1");

        clock.set(claimed.lease().expiresAt().minusMillis(1));

        assertThat(storage.claim(claimRequest("worker-2", 10))).isEmpty();
        assertThat(storage.find(claimed.id())).contains(claimed);
    }

    /** A job whose lease has expired is claimable again, as a new attempt. */
    @Test
    public void claimRetakesAJobWhoseLeaseHasExpired() {
        storage.create(TestJobs.enqueued(QUEUE, clock));
        Job first = claimOne("worker-1");
        Instant expiry = first.lease().expiresAt();

        clock.set(expiry);
        Job second = claimOne("worker-2");

        assertThat(second.id()).isEqualTo(first.id());
        assertThat(second.lease()).isEqualTo(new Lease("worker-2", expiry.plus(LEASE)));
        assertThat(second.attempt()).isEqualTo(2);
        assertThat(second.version()).isEqualTo(first.version() + 1);
        assertThat(states(second)).containsExactly(ENQUEUED, PROCESSING, ENQUEUED, PROCESSING);
        assertThat(second.history().get(2)).isEqualTo(new StateChange.Enqueued(expiry, "lease expired"));
    }

    /** Once another claim retook a job, the former lease holder's writes fail. */
    @Test
    public void theFormerLeaseHolderCannotWriteAfterAnotherClaimRetookTheJob() {
        storage.create(TestJobs.enqueued(QUEUE, clock));
        Job first = claimOne("worker-1");
        clock.set(first.lease().expiresAt());
        Job second = claimOne("worker-2");

        assertThatThrownBy(() -> storage.complete(first)).isInstanceOf(JobVersionConflictException.class);
        assertThatThrownBy(() -> storage.fail(first, FAILURE))
                .isInstanceOf(JobVersionConflictException.class);
        assertThatThrownBy(() -> storage.renewLease(first, LEASE))
                .isInstanceOf(JobVersionConflictException.class);
        assertThat(storage.find(first.id())).contains(second);
    }

    /** SUCCEEDED, FAILED and DELETED jobs are never claimed. */
    @Test
    public void claimNeverTakesSucceededFailedOrDeletedJobs() {
        storage.create(TestJobs.enqueued(QUEUE, clock));
        storage.create(TestJobs.enqueued(QUEUE, clock));
        Job deleted = storage.create(TestJobs.enqueued(QUEUE, clock));
        storage.delete(deleted, "test");
        List<Job> claimed = storage.claim(claimRequest("worker-1", 2));
        storage.complete(claimed.get(0));
        storage.fail(claimed.get(1), FAILURE);

        clock.advance(LEASE.multipliedBy(10));

        assertThat(storage.claim(claimRequest("worker-2", 10))).isEmpty();
    }

    // ---------------------------------------------------------------- lease renewal

    /** Renewing a lease extends it from now, without a state change. */
    @Test
    public void renewLeaseExtendsTheLeaseFromNow() {
        storage.create(TestJobs.enqueued(QUEUE, clock));
        Job claimed = claimOne("worker-1");
        clock.advance(Duration.ofSeconds(20));

        Job renewed = storage.renewLease(claimed, LEASE);

        Instant now = START.plusSeconds(20);
        assertThat(renewed.lease()).isEqualTo(new Lease("worker-1", now.plus(LEASE)));
        assertThat(renewed.version()).isEqualTo(claimed.version() + 1);
        assertThat(renewed.history()).isEqualTo(claimed.history());
        assertThat(storage.find(claimed.id())).contains(renewed);
    }

    /** A renewed lease keeps the job from other claimers until the new expiry. */
    @Test
    public void aRenewedLeaseKeepsTheJobFromOtherClaimers() {
        storage.create(TestJobs.enqueued(QUEUE, clock));
        Job claimed = claimOne("worker-1");
        clock.advance(Duration.ofSeconds(20));
        Job renewed = storage.renewLease(claimed, LEASE);

        clock.set(claimed.lease().expiresAt());
        assertThat(storage.claim(claimRequest("worker-2", 10))).isEmpty();

        clock.set(renewed.lease().expiresAt());
        assertThat(ids(storage.claim(claimRequest("worker-2", 10)))).containsExactly(claimed.id());
    }

    /** An expired lease can still be renewed while no other claim took the job. */
    @Test
    public void anExpiredLeaseCanBeRenewedWhileNoOtherClaimTookTheJob() {
        storage.create(TestJobs.enqueued(QUEUE, clock));
        Job claimed = claimOne("worker-1");
        clock.set(claimed.lease().expiresAt().plusSeconds(1));

        Job renewed = storage.renewLease(claimed, LEASE);

        assertThat(renewed.lease().expiresAt()).isEqualTo(clock.instant().plus(LEASE));
        assertThat(storage.claim(claimRequest("worker-2", 10))).isEmpty();
    }

    /** A holder whose lease expired can still finish the job while no other claim took it. */
    @Test
    public void anExpiredLeaseHolderCanStillCompleteWhileNoOtherClaimTookTheJob() {
        storage.create(TestJobs.enqueued(QUEUE, clock));
        Job claimed = claimOne("worker-1");
        clock.set(claimed.lease().expiresAt().plusSeconds(1));

        Job done = storage.complete(claimed);

        assertThat(done.state()).isEqualTo(SUCCEEDED);
        assertThat(storage.claim(claimRequest("worker-2", 10))).isEmpty();
    }

    /** Only a PROCESSING job's lease can be renewed. */
    @Test
    public void renewLeaseRefusesAJobThatIsNotProcessing() {
        Job job = storage.create(TestJobs.enqueued(QUEUE, clock));

        assertThatThrownBy(() -> storage.renewLease(job, LEASE)).isInstanceOf(IllegalStateException.class);
        assertThat(storage.find(job.id())).contains(job);
    }

    // ---------------------------------------------------------------- complete and fail

    /** Completing moves a PROCESSING job to SUCCEEDED and releases the lease. */
    @Test
    public void completeMovesAProcessingJobToSucceeded() {
        storage.create(TestJobs.enqueued(QUEUE, clock));
        Job claimed = claimOne("worker-1");
        clock.advance(Duration.ofSeconds(3));

        Job done = storage.complete(claimed);

        assertThat(done.state()).isEqualTo(SUCCEEDED);
        assertThat(done.lease()).isNull();
        assertThat(done.version()).isEqualTo(claimed.version() + 1);
        assertThat(done.attempt()).isEqualTo(1);
        assertThat(done.current()).isEqualTo(new StateChange.Succeeded(START.plusSeconds(3)));
        assertThat(storage.find(claimed.id())).contains(done);
    }

    /** Failing moves a PROCESSING job to FAILED with the failure and releases the lease. */
    @Test
    public void failMovesAProcessingJobToFailedWithTheFailure() {
        storage.create(TestJobs.enqueued(QUEUE, clock));
        Job claimed = claimOne("worker-1");
        clock.advance(Duration.ofSeconds(3));

        Job failed = storage.fail(claimed, FAILURE);

        assertThat(failed.state()).isEqualTo(FAILED);
        assertThat(failed.lease()).isNull();
        assertThat(failed.current()).isEqualTo(new StateChange.Failed(START.plusSeconds(3), FAILURE));
        assertThat(storage.find(claimed.id())).contains(failed);
    }

    /** Only a PROCESSING job can be completed or failed. */
    @Test
    public void completeAndFailRefuseAJobThatIsNotProcessing() {
        Job job = storage.create(TestJobs.enqueued(QUEUE, clock));

        assertThatThrownBy(() -> storage.complete(job))
                .isInstanceOf(IllegalJobStateTransitionException.class);
        assertThatThrownBy(() -> storage.fail(job, FAILURE))
                .isInstanceOf(IllegalJobStateTransitionException.class);
        assertThat(storage.find(job.id())).contains(job);
    }

    // ---------------------------------------------------------------- reschedule, enqueue, delete

    /** Rescheduling a PROCESSING job retries it once the new due time comes. */
    @Test
    public void rescheduleRetriesAProcessingJobLater() {
        storage.create(TestJobs.enqueued(QUEUE, clock));
        Job claimed = claimOne("worker-1");
        Instant retryAt = START.plusSeconds(120);

        Job rescheduled = storage.reschedule(claimed, retryAt, "retry");

        assertThat(rescheduled.state()).isEqualTo(SCHEDULED);
        assertThat(rescheduled.lease()).isNull();
        assertThat(rescheduled.current()).isEqualTo(new StateChange.Scheduled(START, retryAt, "retry"));
        assertThat(storage.claim(claimRequest("worker-2", 10))).isEmpty();

        clock.set(retryAt);
        Job retried = claimOne("worker-2");
        assertThat(retried.attempt()).isEqualTo(2);
        assertThat(states(retried)).containsExactly(ENQUEUED, PROCESSING, SCHEDULED, ENQUEUED, PROCESSING);
    }

    /** Rescheduling a SCHEDULED job moves its due time. */
    @Test
    public void rescheduleMovesAScheduledJobsDueTime() {
        Job scheduled = storage.create(TestJobs.scheduled(QUEUE, clock, START.plusSeconds(60)));

        Job moved = storage.reschedule(scheduled, START.plusSeconds(10), "sooner");

        assertThat(moved.readyAt()).contains(START.plusSeconds(10));
        clock.set(START.plusSeconds(10));
        assertThat(ids(storage.claim(claimRequest("worker-1", 10)))).containsExactly(scheduled.id());
    }

    /** Enqueuing a FAILED job makes it claimable again. */
    @Test
    public void enqueueMakesAFailedJobClaimableAgain() {
        storage.create(TestJobs.enqueued(QUEUE, clock));
        Job failed = storage.fail(claimOne("worker-1"), FAILURE);

        Job requeued = storage.enqueue(failed, "manual retry");

        assertThat(requeued.state()).isEqualTo(ENQUEUED);
        assertThat(requeued.current()).isEqualTo(new StateChange.Enqueued(START, "manual retry"));
        assertThat(ids(storage.claim(claimRequest("worker-2", 10)))).containsExactly(failed.id());
    }

    /** Releasing a PROCESSING job requeues it without counting its attempt, and fences the holder. */
    @Test
    public void releaseRequeuesAProcessingJobAndTakesBackItsAttempt() {
        storage.create(TestJobs.enqueued(QUEUE, clock));
        Job claimed = claimOne("worker-1");

        Job released = storage.release(claimed, "server stopped");

        assertThat(released.state()).isEqualTo(ENQUEUED);
        assertThat(released.lease()).isNull();
        assertThat(released.attempt()).isZero();
        assertThat(released.current()).isEqualTo(new StateChange.Enqueued(START, "server stopped"));
        assertThat(storage.find(claimed.id())).contains(released);
        assertThatThrownBy(() -> storage.complete(claimed))
                .isInstanceOf(JobVersionConflictException.class);
        Job reclaimed = claimOne("worker-2");
        assertThat(reclaimed.attempt()).isEqualTo(1);
        assertThat(reclaimed.current()).isEqualTo(new StateChange.Processing(START, "worker-2", 1));
    }

    /** Only a PROCESSING job can be released. */
    @Test
    public void releaseRefusesAJobThatIsNotProcessing() {
        Job job = storage.create(TestJobs.enqueued(QUEUE, clock));

        assertThatThrownBy(() -> storage.release(job, "server stopped"))
                .isInstanceOf(IllegalStateException.class);
        assertThat(storage.find(job.id())).contains(job);
    }

    /** A deleted job stays stored but is never claimed. */
    @Test
    public void deleteKeepsTheJobButNeverClaimsIt() {
        Job job = storage.create(TestJobs.enqueued(QUEUE, clock));

        Job deleted = storage.delete(job, "not needed");

        assertThat(deleted.state()).isEqualTo(DELETED);
        assertThat(deleted.current()).isEqualTo(new StateChange.Deleted(START, "not needed"));
        assertThat(storage.find(job.id())).contains(deleted);
        assertThat(storage.claim(claimRequest("worker-1", 10))).isEmpty();
    }

    /** Deleting a PROCESSING job releases its lease and fences off the holder. */
    @Test
    public void deletingAProcessingJobReleasesItsLeaseAndFencesTheHolder() {
        storage.create(TestJobs.enqueued(QUEUE, clock));
        Job claimed = claimOne("worker-1");

        Job deleted = storage.delete(claimed, "cancelled");

        assertThat(deleted.lease()).isNull();
        assertThatThrownBy(() -> storage.complete(claimed))
                .isInstanceOf(JobVersionConflictException.class);
    }

    /** A DELETED job cannot be deleted again. */
    @Test
    public void deleteRefusesAJobThatIsAlreadyDeleted() {
        Job deleted = storage.delete(storage.create(TestJobs.enqueued(QUEUE, clock)), "first");

        assertThatThrownBy(() -> storage.delete(deleted, "second"))
                .isInstanceOf(IllegalJobStateTransitionException.class);
        assertThat(storage.find(deleted.id())).contains(deleted);
    }

    /** A deleted job can be restored by enqueuing it. */
    @Test
    public void aDeletedJobCanBeRestored() {
        Job deleted = storage.delete(storage.create(TestJobs.enqueued(QUEUE, clock)), "oops");

        Job restored = storage.enqueue(deleted, "restore");

        assertThat(states(restored)).containsExactly(ENQUEUED, DELETED, ENQUEUED);
        assertThat(ids(storage.claim(claimRequest("worker-1", 10)))).containsExactly(deleted.id());
    }

    // ---------------------------------------------------------------- optimistic versioning

    /** Every write moves the version up by exactly one. */
    @Test
    public void everyWriteMovesTheVersionUpByOne() {
        Job job = storage.create(TestJobs.enqueued(QUEUE, clock));
        assertThat(job.version()).isEqualTo(1);

        job = claimOne("worker-1");
        assertThat(job.version()).isEqualTo(2);
        job = storage.renewLease(job, LEASE);
        assertThat(job.version()).isEqualTo(3);
        job = storage.reschedule(job, START, "retry");
        assertThat(job.version()).isEqualTo(4);
        job = claimOne("worker-1");
        assertThat(job.version()).isEqualTo(5);
        job = storage.fail(job, FAILURE);
        assertThat(job.version()).isEqualTo(6);
        job = storage.enqueue(job, "again");
        assertThat(job.version()).isEqualTo(7);
        job = claimOne("worker-1");
        assertThat(job.version()).isEqualTo(8);
        job = storage.complete(job);
        assertThat(job.version()).isEqualTo(9);
        job = storage.delete(job, "cleanup");
        assertThat(job.version()).isEqualTo(10);
        assertThat(storage.find(job.id())).contains(job);
    }

    /** Every write based on a stale version fails and changes nothing. */
    @Test
    public void everyWriteRefusesAStaleVersionAndChangesNothing() {
        Map<String, Function<Job, Job>> processingWrites = Map.of(
                "renewLease", stale -> storage.renewLease(stale, LEASE),
                "complete", storage::complete,
                "fail", stale -> storage.fail(stale, FAILURE),
                "reschedule", stale -> storage.reschedule(stale, START, "retry"),
                "enqueue", stale -> storage.enqueue(stale, "requeue"),
                "delete", stale -> storage.delete(stale, "delete"));

        processingWrites.forEach((name, write) -> {
            storage.create(TestJobs.enqueued(QUEUE, clock));
            Job stale = claimOne("worker-1");
            Job current = storage.renewLease(stale, LEASE);

            assertThatThrownBy(() -> write.apply(stale))
                    .as(name)
                    .isInstanceOfSatisfying(JobVersionConflictException.class, conflict -> {
                        assertThat(conflict.jobId()).isEqualTo(stale.id());
                        assertThat(conflict.expectedVersion()).isEqualTo(stale.version());
                        assertThat(conflict.actualVersion()).isEqualTo(current.version());
                    });
            assertThat(storage.find(stale.id())).as(name).contains(current);
            storage.delete(current, "done with " + name);
        });
    }

    /** Every write to an unknown job fails. */
    @Test
    public void everyWriteRefusesAnUnknownJob() {
        Job unknown = TestJobs.enqueued(QUEUE, clock).claim(START, "worker-1", LEASE);
        List<Callable<Job>> writes = List.of(
                () -> storage.renewLease(unknown, LEASE),
                () -> storage.complete(unknown),
                () -> storage.fail(unknown, FAILURE),
                () -> storage.reschedule(unknown, START, "retry"),
                () -> storage.enqueue(unknown, "requeue"),
                () -> storage.delete(unknown, "delete"));

        for (Callable<Job> write : writes) {
            assertThatThrownBy(write::call).isInstanceOf(JobNotFoundException.class);
        }
        assertThat(storage.find(unknown.id())).isEmpty();
    }

    // ---------------------------------------------------------------- query by state

    /** Querying by state pages through the jobs oldest first, with the total. */
    @Test
    public void findByStatePagesThroughJobsOldestFirst() {
        List<Job> jobs = createEnqueued(5);

        Page<Job> first = storage.findByState(ENQUEUED, PageRequest.first(2));
        Page<Job> second = storage.findByState(ENQUEUED, first.request().next());
        Page<Job> third = storage.findByState(ENQUEUED, second.request().next());

        assertThat(ids(first.items())).containsExactly(jobs.get(0).id(), jobs.get(1).id());
        assertThat(ids(second.items())).containsExactly(jobs.get(2).id(), jobs.get(3).id());
        assertThat(ids(third.items())).containsExactly(jobs.get(4).id());
        assertThat(List.of(first.total(), second.total(), third.total())).containsOnly(5L);
        assertThat(first.hasNext()).isTrue();
        assertThat(third.hasNext()).isFalse();
    }

    /** A page past the end is empty but still carries the total. */
    @Test
    public void findByStateReturnsAnEmptyPagePastTheEnd() {
        createEnqueued(3);

        Page<Job> page = storage.findByState(ENQUEUED, new PageRequest(10, 5));

        assertThat(page.items()).isEmpty();
        assertThat(page.total()).isEqualTo(3);
        assertThat(page.hasNext()).isFalse();
    }

    /** Querying by state returns only jobs in that state. */
    @Test
    public void findByStateReturnsOnlyJobsInThatState() {
        List<Job> jobs = createEnqueued(3);
        Job claimed = claimOne("worker-1");
        storage.create(TestJobs.scheduled(QUEUE, clock, START.plusSeconds(60)));

        assertThat(ids(storage.findByState(ENQUEUED, PageRequest.first(10)).items()))
                .containsExactly(jobs.get(1).id(), jobs.get(2).id());
        assertThat(storage.findByState(PROCESSING, PageRequest.first(10)).items()).containsExactly(claimed);
        assertThat(storage.findByState(SCHEDULED, PageRequest.first(10)).total()).isEqualTo(1);
        assertThat(storage.findByState(SUCCEEDED, PageRequest.first(10)).total()).isZero();
    }

    // ---------------------------------------------------------------- concurrency

    /** Concurrent claimers never take the same job, and together take every job. */
    @Test
    public void concurrentClaimersNeverTakeTheSameJob() {
        int jobCount = 400;
        createEnqueued(jobCount);

        Map<JobId, String> owners = claimConcurrently(16, 7);

        assertThat(owners).hasSize(jobCount);
        for (Map.Entry<JobId, String> claim : owners.entrySet()) {
            Job stored = storage.find(claim.getKey()).orElseThrow();
            assertThat(stored.state()).isEqualTo(PROCESSING);
            assertThat(stored.lease().owner()).isEqualTo(claim.getValue());
            assertThat(stored.attempt()).isEqualTo(1);
        }
        assertThat(storage.claim(claimRequest("late-worker", 10))).isEmpty();
    }

    /** Concurrent claimers retake each job with an expired lease exactly once. */
    @Test
    public void concurrentClaimersRetakeEachExpiredLeaseExactlyOnce() {
        int jobCount = 200;
        createEnqueued(jobCount);
        List<Job> firstClaims = new ArrayList<>();
        while (firstClaims.size() < jobCount) {
            firstClaims.addAll(storage.claim(claimRequest("first-worker", 50)));
        }
        clock.advance(LEASE);

        Map<JobId, String> owners = claimConcurrently(16, 5);

        assertThat(owners.keySet()).containsExactlyInAnyOrderElementsOf(ids(firstClaims));
        for (Job first : firstClaims) {
            Job stored = storage.find(first.id()).orElseThrow();
            assertThat(stored.attempt()).isEqualTo(2);
            assertThat(stored.lease().owner()).isEqualTo(owners.get(first.id()));
            assertThatThrownBy(() -> storage.complete(first))
                    .isInstanceOf(JobVersionConflictException.class);
        }
    }

    /** Under concurrency, only jobs whose lease expired are retaken; renewed ones are not. */
    @Test
    public void onlyJobsWhoseLeaseExpiredAreRetakenUnderConcurrency() {
        int jobCount = 100;
        createEnqueued(jobCount);
        List<Job> claims = storage.claim(claimRequest("first-worker", jobCount));
        clock.advance(LEASE.dividedBy(2));
        Set<JobId> renewed = ConcurrentHashMap.newKeySet();
        for (int i = 0; i < claims.size(); i += 2) {
            renewed.add(storage.renewLease(claims.get(i), LEASE).id());
        }
        clock.set(claims.getFirst().lease().expiresAt());

        Map<JobId, String> owners = claimConcurrently(8, 4);

        assertThat(owners).hasSize(jobCount / 2);
        assertThat(owners.keySet()).doesNotContainAnyElementsOf(renewed);
    }

    /** Of many concurrent writers of the same version, exactly one succeeds. */
    @Test
    public void concurrentWritersOfTheSameVersionHaveExactlyOneWinner() {
        Job job = storage.create(TestJobs.enqueued(QUEUE, clock));
        int writers = 32;
        var wins = new AtomicInteger();
        var conflicts = new AtomicInteger();

        runConcurrently(writers, writer -> {
            try {
                storage.reschedule(job, START.plusSeconds(writer), "writer-" + writer);
                wins.incrementAndGet();
            } catch (JobVersionConflictException e) {
                conflicts.incrementAndGet();
            }
        });

        assertThat(wins).hasValue(1);
        assertThat(conflicts).hasValue(writers - 1);
        Job stored = storage.find(job.id()).orElseThrow();
        assertThat(stored.version()).isEqualTo(job.version() + 1);
        assertThat(stored.history()).hasSize(2);
    }

    /** Racing claims and deletes: each job is claimed or deleted, never both. */
    @Test
    public void aJobIsEitherClaimedOrDeletedNeverBoth() {
        int jobCount = 200;
        List<Job> jobs = createEnqueued(jobCount);
        Set<JobId> deleted = ConcurrentHashMap.newKeySet();
        Set<JobId> claimed = ConcurrentHashMap.newKeySet();

        runConcurrently(8, worker -> {
            if (worker % 2 == 0) {
                // Deleters work from the newest job back while claimers take the oldest first, so the
                // two meet in the middle and race for the same jobs.
                for (Job job : jobs.reversed()) {
                    try {
                        storage.delete(job, "deleter-" + worker);
                        deleted.add(job.id());
                    } catch (JobVersionConflictException e) {
                        // Claimed or deleted by another worker first.
                    }
                }
            } else {
                List<Job> batch;
                do {
                    batch = storage.claim(claimRequest("claimer-" + worker, 5));
                    batch.forEach(job -> claimed.add(job.id()));
                } while (!batch.isEmpty());
            }
        });

        assertThat(Collections.disjoint(deleted, claimed)).as("no job both deleted and claimed").isTrue();
        assertThat(deleted.size() + claimed.size()).isEqualTo(jobCount);
        for (Job job : jobs) {
            JobState expected = deleted.contains(job.id()) ? DELETED : PROCESSING;
            assertThat(storage.find(job.id()).orElseThrow().state()).isEqualTo(expected);
        }
    }

    // ---------------------------------------------------------------- expired leases

    /** Only PROCESSING jobs whose lease has expired are found, earliest expiry first. */
    @Test
    public void findExpiredLeasesReturnsOnlyJobsWhoseLeaseExpired() {
        createEnqueued(4);
        Job first = claimOne("worker-1");
        clock.advance(Duration.ofSeconds(1));
        Job second = claimOne("worker-2");
        Job renewed = claimOne("worker-3");
        clock.advance(Duration.ofSeconds(10));
        storage.renewLease(renewed, LEASE);

        clock.set(first.lease().expiresAt().minusMillis(1));
        assertThat(storage.findExpiredLeases(10)).isEmpty();

        clock.set(second.lease().expiresAt());
        assertThat(ids(storage.findExpiredLeases(10))).containsExactly(first.id(), second.id());
        assertThat(storage.findExpiredLeases(10)).first().isEqualTo(first);
        assertThat(ids(storage.findExpiredLeases(1))).containsExactly(first.id());
    }

    /** A job whose lease expired is recovered by enqueuing it, which fences off the former holder. */
    @Test
    public void anExpiredLeaseIsRecoveredByEnqueuingTheJob() {
        storage.create(TestJobs.enqueued(QUEUE, clock));
        Job claimed = claimOne("worker-1");
        clock.set(claimed.lease().expiresAt());
        Job orphan = storage.findExpiredLeases(10).getFirst();

        Job recovered = storage.enqueue(orphan, "lease expired");

        assertThat(recovered.state()).isEqualTo(ENQUEUED);
        assertThat(recovered.attempt()).isEqualTo(1);
        assertThat(storage.findExpiredLeases(10)).isEmpty();
        assertThatThrownBy(() -> storage.complete(claimed)).isInstanceOf(JobVersionConflictException.class);
        assertThat(claimOne("worker-2").attempt()).isEqualTo(2);
    }

    // ---------------------------------------------------------------- purge

    /** Purging removes, for good, only the jobs in the state that entered it long enough ago. */
    @Test
    public void purgeRemovesOnlyOldJobsInTheState() {
        createEnqueued(3);
        Job old = storage.complete(claimOne("worker-1"));
        Job failed = storage.fail(claimOne("worker-1"), FAILURE);
        clock.advance(Duration.ofSeconds(10));
        Job recent = storage.complete(claimOne("worker-1"));
        clock.advance(Duration.ofSeconds(50));

        int purged = storage.purge(SUCCEEDED, Duration.ofSeconds(60), 100);

        assertThat(purged).isEqualTo(1);
        assertThat(storage.find(old.id())).isEmpty();
        assertThat(storage.find(recent.id())).contains(recent);
        assertThat(storage.find(failed.id())).contains(failed);
        assertThat(storage.findByState(SUCCEEDED, PageRequest.first(10)).total()).isEqualTo(1);
    }

    /** Purging takes at most its limit, oldest first, and a zero age purges everything in the state. */
    @Test
    public void purgeTakesAtMostTheLimit() {
        createEnqueued(3);
        List<Job> deleted = new ArrayList<>();
        for (Job job : storage.claim(claimRequest("worker-1", 3))) {
            deleted.add(storage.delete(job, "test"));
            clock.advance(Duration.ofSeconds(1));
        }

        assertThat(storage.purge(DELETED, Duration.ZERO, 2)).isEqualTo(2);
        assertThat(storage.find(deleted.get(0).id())).isEmpty();
        assertThat(storage.find(deleted.get(1).id())).isEmpty();
        assertThat(storage.purge(DELETED, Duration.ZERO, 2)).isEqualTo(1);
        assertThat(storage.purge(DELETED, Duration.ZERO, 2)).isZero();
    }

    /** Jobs that can still run are never purged. */
    @Test
    public void purgeRefusesStatesAJobCanStillRunFrom() {
        storage.create(TestJobs.enqueued(QUEUE, clock));
        for (JobState state : List.of(SCHEDULED, ENQUEUED, PROCESSING)) {
            assertThatThrownBy(() -> storage.purge(state, Duration.ZERO, 10))
                    .as(state.name())
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(storage.findByState(ENQUEUED, PageRequest.first(10)).total()).isEqualTo(1);
    }

    // ---------------------------------------------------------------- servers

    /** A first heartbeat stores the server; later ones replace what it announced and move its last time. */
    @Test
    public void heartbeatStoresAServerAndRefreshesIt() {
        ServerInfo announced = server("server-1", 4);

        ServerStatus first = storage.heartbeat(announced);
        clock.advance(Duration.ofSeconds(5));
        ServerInfo changed = new ServerInfo("server-1", "renamed", List.of(QUEUE, "other"), 8);
        ServerStatus second = storage.heartbeat(changed);

        assertThat(first).isEqualTo(new ServerStatus(announced, START, START));
        assertThat(second).isEqualTo(new ServerStatus(changed, START, START.plusSeconds(5)));
        assertThat(storage.findServers()).containsExactly(second);
    }

    /** Servers are listed in the order storage first heard from them. */
    @Test
    public void findServersListsTheOldestFirst() {
        storage.heartbeat(server("server-b", 1));
        clock.advance(Duration.ofSeconds(1));
        storage.heartbeat(server("server-a", 1));
        clock.advance(Duration.ofSeconds(1));
        storage.heartbeat(server("server-b", 1));

        assertThat(storage.findServers()).extracting(ServerStatus::id).containsExactly("server-b", "server-a");
    }

    /** A server that shuts down is forgotten. */
    @Test
    public void removeServerForgetsTheServer() {
        storage.heartbeat(server("server-1", 1));
        storage.heartbeat(server("server-2", 1));

        assertThat(storage.removeServer("server-1")).isTrue();
        assertThat(storage.removeServer("server-1")).isFalse();
        assertThat(storage.findServers()).extracting(ServerStatus::id).containsExactly("server-2");
    }

    /** Servers silent for the timeout are forgotten; the others stay. */
    @Test
    public void removeServersSilentForForgetsOnlySilentServers() {
        storage.heartbeat(server("silent", 1));
        storage.heartbeat(server("alive", 1));
        clock.advance(Duration.ofSeconds(30));
        storage.heartbeat(server("alive", 1));
        clock.advance(Duration.ofSeconds(30));

        assertThat(storage.removeServersSilentFor(Duration.ofSeconds(31))).isEqualTo(1);
        assertThat(storage.findServers()).extracting(ServerStatus::id).containsExactly("alive");
        assertThat(storage.removeServersSilentFor(Duration.ofSeconds(31))).isZero();
    }

    // ---------------------------------------------------------------- master lease

    /** The first server to ask becomes master and keeps the lease until it expires. */
    @Test
    public void theMasterLeaseIsExclusiveUntilItExpires() {
        Duration lease = Duration.ofSeconds(20);

        assertThat(storage.acquireMaster("server-1", lease)).isTrue();
        assertThat(storage.acquireMaster("server-2", lease)).isFalse();

        clock.advance(Duration.ofSeconds(15));
        assertThat(storage.acquireMaster("server-1", lease)).as("renewed by its holder").isTrue();
        clock.advance(Duration.ofSeconds(15));
        assertThat(storage.acquireMaster("server-2", lease)).as("still renewed").isFalse();

        clock.advance(Duration.ofSeconds(5));
        assertThat(storage.acquireMaster("server-2", lease)).as("expired, so taken over").isTrue();
        assertThat(storage.acquireMaster("server-1", lease)).isFalse();
    }

    /** A master that gives up its lease lets another server take over at once. */
    @Test
    public void releasingTheMasterLeaseLetsAnotherServerTakeOver() {
        Duration lease = Duration.ofSeconds(20);
        storage.acquireMaster("server-1", lease);

        storage.releaseMaster("server-2");
        assertThat(storage.acquireMaster("server-2", lease)).as("only the holder can release").isFalse();

        storage.releaseMaster("server-1");
        assertThat(storage.acquireMaster("server-2", lease)).isTrue();
    }

    /** Of many servers asking at once, exactly one becomes master. */
    @Test
    public void concurrentServersElectExactlyOneMaster() {
        Set<String> masters = ConcurrentHashMap.newKeySet();

        runConcurrently(16, server -> {
            if (storage.acquireMaster("server-" + server, Duration.ofSeconds(20))) {
                masters.add("server-" + server);
            }
        });

        assertThat(masters).hasSize(1);
    }

    // ---------------------------------------------------------------- helpers

    // ---------------------------------------------------------------- logs and progress

    /** Lines come back as written, numbered from 1 across calls and attempts. */
    @Test
    public void appendLogNumbersLinesInOrder() {
        JobId id = storage.create(TestJobs.enqueued(QUEUE, clock)).id();
        assertThat(storage.findLog(id, 0, 10)).isEmpty();
        JobLogLine first = JobLogLine.of(1, START.plusNanos(1_234_567), JobLogLevel.DEBUG, "opening");
        JobLogLine second = JobLogLine.of(1, START.plusSeconds(1), JobLogLevel.WARN, "retrying\n  the \"feed\"");
        JobLogLine third = JobLogLine.of(2, START.plusSeconds(2), JobLogLevel.ERROR, "");
        JobLogLine fourth = JobLogLine.of(2, START.plusSeconds(3), JobLogLevel.INFO, "done");

        storage.appendLog(id, List.of(first, second));
        storage.appendLog(id, List.of());
        storage.appendLog(id, List.of(third, fourth));

        assertThat(storage.findLog(id, 0, 10)).containsExactly(first.withSequence(1), second.withSequence(2),
                third.withSequence(3), fourth.withSequence(4));
    }

    /** A reader that remembers the last line it saw reads only what follows, a page at a time. */
    @Test
    public void findLogReadsOnFromASequence() {
        JobId id = storage.create(TestJobs.enqueued(QUEUE, clock)).id();
        storage.appendLog(id, logLines(5));

        assertThat(sequences(storage.findLog(id, 2, 10))).containsExactly(3L, 4L, 5L);
        assertThat(sequences(storage.findLog(id, 2, 2))).containsExactly(3L, 4L);
        assertThat(storage.findLog(id, 5, 10)).isEmpty();
        assertThat(storage.findLog(id, Long.MAX_VALUE, 10)).isEmpty();
        assertThatThrownBy(() -> storage.findLog(id, 0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.findLog(id, 0, PageRequest.MAX_LIMIT + 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** A job keeps its latest lines only, and their numbers tell how many were dropped. */
    @Test
    public void aLogKeepsOnlyItsLatestLines() {
        JobId id = storage.create(TestJobs.enqueued(QUEUE, clock)).id();
        storage.appendLog(id, logLines(JobConstraints.MAX_LOG_LINES - 1));
        storage.appendLog(id, logLines(3));

        List<JobLogLine> kept = storage.findLog(id, 0, PageRequest.MAX_LIMIT);
        assertThat(kept).hasSize(JobConstraints.MAX_LOG_LINES);
        assertThat(kept.getFirst().sequence()).isEqualTo(3);
        assertThat(kept.getFirst().message()).isEqualTo("line 3");
        assertThat(kept.getLast().sequence()).isEqualTo(JobConstraints.MAX_LOG_LINES + 2);
        assertThat(sequences(storage.findLog(id, 1, 2))).as("from the oldest line kept").containsExactly(3L, 4L);

        storage.appendLog(id, logLines(JobConstraints.MAX_LOG_LINES));
        assertThat(storage.findLog(id, 0, 1).getFirst().sequence()).isEqualTo(JobConstraints.MAX_LOG_LINES + 3);
        List<JobLogLine> tooMany = logLines(JobConstraints.MAX_LOG_LINES + 1);
        assertThatThrownBy(() -> storage.appendLog(id, tooMany)).isInstanceOf(IllegalArgumentException.class);
    }

    /** The longest message, of characters that take the most bytes, and awkward text survive storage. */
    @Test
    public void aLogKeepsMessagesExactly() {
        JobId id = storage.create(TestJobs.enqueued(QUEUE, clock)).id();
        List<String> messages = List.of(
                "\ud83d\ude80".repeat(JobConstraints.MAX_LOG_MESSAGE_LENGTH), "tab\tquote'\\ \u0001 \u2028", "  ");

        storage.appendLog(id, messages.stream().map(m -> JobLogLine.of(1, START, JobLogLevel.INFO, m)).toList());

        assertThat(storage.findLog(id, 0, 10)).extracting(JobLogLine::message).containsExactlyElementsOf(messages);
    }

    /** Progress is replaced by later progress, but never by an earlier run's. */
    @Test
    public void saveProgressKeepsTheLatestRunsProgress() {
        JobId id = storage.create(TestJobs.enqueued(QUEUE, clock)).id();
        assertThat(storage.findProgress(id)).isEmpty();
        var first = new JobProgress(1, 3, Long.MAX_VALUE, START.plusNanos(1_234_567));
        var second = new JobProgress(2, 0, 10, START.plusSeconds(1));
        var third = new JobProgress(2, 5, 10, START.plusSeconds(2));

        storage.saveProgress(id, first);
        assertThat(storage.findProgress(id)).contains(first);
        storage.saveProgress(id, second);
        storage.saveProgress(id, third);
        storage.saveProgress(id, new JobProgress(1, 9, 9, START.plusSeconds(3)));
        assertThat(storage.findProgress(id)).contains(third);

        storage.appendLog(id, logLines(1));
        assertThat(storage.findProgress(id)).as("a log line leaves progress alone").contains(third);
    }

    /** The run a job was released from cannot overwrite the progress of the next, though both are the same attempt. */
    @Test
    public void saveProgressIgnoresTheRunAJobWasReleasedFrom() {
        createEnqueued(1);
        Job first = claimOne("worker-1");
        storage.saveProgress(first.id(), new JobProgress(first.run(), 8, 10, START));
        storage.release(first, "server stopped");
        Job second = claimOne("worker-2");
        assertThat(second.attempt()).isEqualTo(first.attempt());
        var current = new JobProgress(second.run(), 1, 10, START);

        storage.saveProgress(second.id(), current);
        storage.saveProgress(first.id(), new JobProgress(first.run(), 9, 10, START.plusSeconds(1)));

        assertThat(storage.findProgress(second.id())).contains(current);
    }

    /** Writing logs and progress leaves the job and its version alone, so a lease holder's writes go on. */
    @Test
    public void logsAndProgressDoNotChangeTheJob() {
        createEnqueued(1);
        Job claimed = claimOne("worker");

        storage.appendLog(claimed.id(), logLines(2));
        storage.saveProgress(claimed.id(), new JobProgress(1, 1, 2, START));

        assertThat(storage.find(claimed.id())).contains(claimed);
        assertThat(storage.complete(storage.renewLease(claimed, LEASE)).state()).isEqualTo(SUCCEEDED);
        assertThat(storage.findLog(claimed.id(), 0, 10)).as("kept after the job finished").hasSize(2);
        assertThat(storage.findProgress(claimed.id())).isPresent();
    }

    /** An unknown job has no log or progress, and none can be written. */
    @Test
    public void logsAndProgressNeedAJob() {
        JobId unknown = JobId.newId(clock);

        assertThatThrownBy(() -> storage.appendLog(unknown, logLines(1))).isInstanceOf(JobNotFoundException.class);
        assertThatThrownBy(() -> storage.saveProgress(unknown, new JobProgress(1, 1, 2, START)))
                .isInstanceOf(JobNotFoundException.class);
        assertThat(storage.findLog(unknown, 0, 10)).isEmpty();
        assertThat(storage.findProgress(unknown)).isEmpty();
    }

    /** Purging a job removes its log and progress, and leaves other jobs' alone. */
    @Test
    public void purgeRemovesLogsAndProgress() {
        Job purged = storage.create(TestJobs.enqueued(QUEUE, clock));
        Job kept = storage.create(TestJobs.enqueued(QUEUE, clock));
        for (Job job : List.of(purged, kept)) {
            storage.appendLog(job.id(), logLines(2));
            storage.saveProgress(job.id(), new JobProgress(1, 1, 2, START));
        }
        storage.delete(purged, "test");

        assertThat(storage.purge(DELETED, Duration.ZERO, 10)).isEqualTo(1);

        assertThat(storage.findLog(purged.id(), 0, 10)).isEmpty();
        assertThat(storage.findProgress(purged.id())).isEmpty();
        assertThatThrownBy(() -> storage.appendLog(purged.id(), logLines(1))).isInstanceOf(JobNotFoundException.class);
        assertThat(storage.findLog(kept.id(), 0, 10)).hasSize(2);
        assertThat(storage.findProgress(kept.id())).isPresent();
    }

    /** Concurrent writers of one log share no number, lose no line and do not interleave their batches. */
    @Test
    public void concurrentAppendsNumberEveryLineOnce() {
        JobId id = storage.create(TestJobs.enqueued(QUEUE, clock)).id();
        int writers = 20;
        int batches = 5;

        runConcurrently(writers, writer -> {
            for (int batch = 0; batch < batches; batch++) {
                String name = writer + "/" + batch;
                storage.appendLog(id, IntStream.range(0, 3)
                        .mapToObj(i -> JobLogLine.of(1, START, JobLogLevel.INFO, name + "/" + i))
                        .toList());
            }
        });

        List<JobLogLine> lines = storage.findLog(id, 0, PageRequest.MAX_LIMIT);
        assertThat(sequences(lines))
                .containsExactlyElementsOf(LongStream.rangeClosed(1, writers * batches * 3L).boxed().toList());
        assertThat(lines).extracting(JobLogLine::message).doesNotHaveDuplicates();
        for (int i = 0; i < lines.size(); i += 3) {
            String name = lines.get(i).message().substring(0, lines.get(i).message().lastIndexOf('/'));
            assertThat(lines.subList(i, i + 3)).extracting(JobLogLine::message)
                    .containsExactly(name + "/0", name + "/1", name + "/2");
        }
    }

    private static List<JobLogLine> logLines(int count) {
        return IntStream.rangeClosed(1, count)
                .mapToObj(i -> JobLogLine.of(1, START, JobLogLevel.INFO, "line " + i))
                .toList();
    }

    private static List<Long> sequences(List<JobLogLine> lines) {
        return lines.stream().map(JobLogLine::sequence).toList();
    }

    private static ServerInfo server(String id, int workerCount) {
        return new ServerInfo(id, "test " + id, List.of(QUEUE), workerCount);
    }

    /**
     * Makes a claim request on {@link #QUEUE} with the {@link #LEASE} duration.
     *
     * @param owner the claimer
     * @param limit the most jobs to claim
     * @return the request
     */
    protected ClaimRequest claimRequest(String owner, int limit) {
        return new ClaimRequest(QUEUE, owner, limit, LEASE);
    }

    /**
     * Creates ENQUEUED jobs on {@link #QUEUE}, one millisecond apart, so their ready order is their
     * creation order.
     *
     * @param count how many
     * @return the stored jobs, oldest first
     */
    protected List<Job> createEnqueued(int count) {
        List<Job> jobs = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            jobs.add(storage.create(TestJobs.enqueued(QUEUE, clock)));
            clock.advance(Duration.ofMillis(1));
        }
        return jobs;
    }

    private Job claimOne(String owner) {
        List<Job> claimed = storage.claim(claimRequest(owner, 1));
        assertThat(claimed).as("jobs claimed by " + owner).hasSize(1);
        return claimed.getFirst();
    }

    /**
     * Runs {@code claimers} claimers on virtual threads, each claiming batches of {@code batchSize}
     * until a claim returns nothing, and fails if two claims took the same job.
     */
    private Map<JobId, String> claimConcurrently(int claimers, int batchSize) {
        Map<JobId, String> owners = new ConcurrentHashMap<>();
        var duplicates = new ConcurrentLinkedQueue<String>();
        runConcurrently(claimers, claimer -> {
            String owner = "claimer-" + claimer;
            List<Job> batch;
            do {
                batch = storage.claim(claimRequest(owner, batchSize));
                for (Job job : batch) {
                    String previous = owners.putIfAbsent(job.id(), owner);
                    if (previous != null) {
                        duplicates.add(job.id() + " claimed by " + previous + " and " + owner);
                    }
                }
            } while (!batch.isEmpty());
        });
        assertThat(duplicates).as("jobs claimed twice").isEmpty();
        return owners;
    }

    /**
     * Starts {@code tasks} tasks on virtual threads at the same moment and waits for all of them.
     *
     * @param tasks how many tasks to run
     * @param task the task, given its index
     */
    protected static void runConcurrently(int tasks, IntConsumerTask task) {
        var start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = IntStream.range(0, tasks)
                    .<Future<?>>mapToObj(index -> executor.submit(() -> {
                        start.await();
                        task.run(index);
                        return null;
                    }))
                    .toList();
            start.countDown();
            for (Future<?> future : futures) {
                try {
                    future.get(CONCURRENT_TEST_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
                } catch (ExecutionException e) {
                    throw new AssertionError("a concurrent task failed", e.getCause());
                } catch (InterruptedException | TimeoutException e) {
                    throw new AssertionError("concurrent tasks did not finish in " + CONCURRENT_TEST_TIMEOUT, e);
                }
            }
        }
    }

    private static List<JobState> states(Job job) {
        return job.history().stream().map(StateChange::state).toList();
    }

    private static List<JobId> ids(List<Job> jobs) {
        return jobs.stream().map(Job::id).toList();
    }

    /** A task that {@link #runConcurrently} runs, given its index. */
    @FunctionalInterface
    protected interface IntConsumerTask {

        /**
         * Runs the task.
         *
         * @param index the task's index, from 0
         * @throws Exception if the task fails
         */
        void run(int index) throws Exception;
    }
}
