package io.github.kigsmtua.milau.core.job;

import static io.github.kigsmtua.milau.core.job.JobState.DELETED;
import static io.github.kigsmtua.milau.core.job.JobState.ENQUEUED;
import static io.github.kigsmtua.milau.core.job.JobState.FAILED;
import static io.github.kigsmtua.milau.core.job.JobState.PROCESSING;
import static io.github.kigsmtua.milau.core.job.JobState.SCHEDULED;
import static io.github.kigsmtua.milau.core.job.JobState.SUCCEEDED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class JobTest {

    private static final Instant T0 = Instant.parse("2026-12-21T10:00:00Z");
    private static final Instant T1 = T0.plusSeconds(1);
    private static final Instant T2 = T0.plusSeconds(2);
    private static final Lease LEASE = new Lease("worker-1", T0.plusSeconds(30));
    private static final JobFailure FAILURE = new JobFailure("java.io.IOException", "disk full", "");

    static JobDescriptor descriptor() {
        return new JobDescriptor(
                JobId.newId(), "email.send-welcome", "default", "Welcome user 42", "{\"userId\":42}",
                List.of("onboarding"), Map.of("tenant", "acme"), 3, T0);
    }

    /** A stored-looking job in {@code state}, reached by legal moves from a new job. */
    static Job jobIn(JobState state) {
        Job enqueued = Job.enqueued(descriptor());
        Job processing = enqueued.startProcessing(T0, LEASE);
        Job job = switch (state) {
            case SCHEDULED -> Job.scheduled(descriptor(), T0.plusSeconds(60));
            case ENQUEUED -> enqueued;
            case PROCESSING -> processing;
            case SUCCEEDED -> processing.succeed(T0);
            case FAILED -> processing.fail(T0, FAILURE);
            case DELETED -> enqueued.delete(T0, "test");
        };
        return job.withVersion(7);
    }

    /** Asks {@code job} to move to {@code target} at {@link #T1} with the method for that target. */
    static Job move(Job job, JobState target) {
        return switch (target) {
            case SCHEDULED -> job.schedule(T1, T2, "retry");
            case ENQUEUED -> job.enqueue(T1, "requeue");
            case PROCESSING -> job.startProcessing(T1, new Lease("worker-2", T2));
            case SUCCEEDED -> job.succeed(T1);
            case FAILED -> job.fail(T1, FAILURE);
            case DELETED -> job.delete(T1, "cleanup");
        };
    }

    static Stream<Arguments> legalTransitions() {
        return everyPair().filter(pair -> pair.from().canTransitionTo(pair.to())).map(Pair::arguments);
    }

    static Stream<Arguments> illegalTransitions() {
        return everyPair().filter(pair -> !pair.from().canTransitionTo(pair.to())).map(Pair::arguments);
    }

    @Test
    void theTablesSplitAllThirtySixPairs() {
        assertThat(legalTransitions().count() + illegalTransitions().count()).isEqualTo(36);
        assertThat(legalTransitions().count()).isEqualTo(19);
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("legalTransitions")
    void aLegalMoveAppendsOneTimestampedStateChange(JobState from, JobState to) {
        Job job = jobIn(from);

        Job moved = move(job, to);

        assertThat(moved.state()).isEqualTo(to);
        assertThat(moved.history()).hasSize(job.history().size() + 1);
        assertThat(moved.history().subList(0, job.history().size())).isEqualTo(job.history());
        assertThat(moved.current().at()).isEqualTo(T1);
        assertThat(moved.updatedAt()).isEqualTo(T1);
        assertThat(moved.version()).isEqualTo(job.version());
        assertThat(moved.descriptor()).isEqualTo(job.descriptor());
        assertThat(moved.lease() != null).isEqualTo(to == PROCESSING);
        assertThat(moved.attempt()).isEqualTo(to == PROCESSING ? job.attempt() + 1 : job.attempt());
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("illegalTransitions")
    void anIllegalMoveThrowsAndLeavesTheJobUnchanged(JobState from, JobState to) {
        Job job = jobIn(from);
        Job copy = new Job(job.descriptor(), job.version(), job.attempt(), job.history(), job.lease());

        assertThatThrownBy(() -> move(job, to))
                .isInstanceOfSatisfying(IllegalJobStateTransitionException.class, e -> {
                    assertThat(e.jobId()).isEqualTo(job.id());
                    assertThat(e.from()).isEqualTo(from);
                    assertThat(e.to()).isEqualTo(to);
                });
        assertThat(job).isEqualTo(copy);
    }

    @Test
    void stateChangesCarryTheirFacts() {
        Job job = Job.enqueued(descriptor())
                .startProcessing(T0, LEASE)
                .schedule(T1, T2, "retry")
                .enqueue(T2, "due")
                .startProcessing(T2, new Lease("worker-2", T2.plusSeconds(30)))
                .fail(T2, FAILURE)
                .delete(T2, "cleanup");

        assertThat(job.history()).containsExactly(
                new StateChange.Enqueued(T0, "created"),
                new StateChange.Processing(T0, "worker-1", 1),
                new StateChange.Scheduled(T1, T2, "retry"),
                new StateChange.Enqueued(T2, "due"),
                new StateChange.Processing(T2, "worker-2", 2),
                new StateChange.Failed(T2, FAILURE),
                new StateChange.Deleted(T2, "cleanup"));
        assertThat(job.attempt()).isEqualTo(2);
    }

    @Test
    void newJobsStartAtVersionZeroWithOneStateChange() {
        JobDescriptor descriptor = descriptor();

        Job enqueued = Job.enqueued(descriptor);
        Job scheduled = Job.scheduled(descriptor, T2);

        assertThat(enqueued.version()).isZero();
        assertThat(enqueued.attempt()).isZero();
        assertThat(enqueued.history()).containsExactly(new StateChange.Enqueued(T0, "created"));
        assertThat(scheduled.history()).containsExactly(new StateChange.Scheduled(T0, T2, "created"));
        assertThat(enqueued.id()).isEqualTo(descriptor.id());
        assertThat(enqueued.createdAt()).isEqualTo(T0);
    }

    @Test
    void delegatesDescriptorFields() {
        Job job = Job.enqueued(descriptor());

        assertThat(job.type()).isEqualTo("email.send-welcome");
        assertThat(job.queue()).isEqualTo("default");
        assertThat(job.name()).isEqualTo("Welcome user 42");
        assertThat(job.args()).isEqualTo("{\"userId\":42}");
        assertThat(job.labels()).containsExactly("onboarding");
        assertThat(job.metadata()).containsEntry("tenant", "acme");
        assertThat(job.maxRetries()).isEqualTo(3);
    }

    @Test
    void readyAtFollowsTheState() {
        assertThat(jobIn(ENQUEUED).readyAt()).contains(T0);
        assertThat(jobIn(SCHEDULED).readyAt()).contains(T0.plusSeconds(60));
        assertThat(jobIn(PROCESSING).readyAt()).contains(LEASE.expiresAt());
        assertThat(jobIn(SUCCEEDED).readyAt()).isEmpty();
        assertThat(jobIn(FAILED).readyAt()).isEmpty();
        assertThat(jobIn(DELETED).readyAt()).isEmpty();
    }

    @Test
    void claimTakesAnEnqueuedJobStraightToProcessing() {
        Job claimed = jobIn(ENQUEUED).claim(T1, "worker-2", Duration.ofSeconds(10));

        assertThat(claimed.history().stream().map(StateChange::state)).containsExactly(ENQUEUED, PROCESSING);
        assertThat(claimed.lease()).isEqualTo(new Lease("worker-2", T1.plusSeconds(10)));
        assertThat(claimed.attempt()).isEqualTo(1);
    }

    @Test
    void claimRecordsWhyADueScheduledJobBecameReady() {
        Job scheduled = jobIn(SCHEDULED);
        Instant due = scheduled.readyAt().orElseThrow();

        assertThat(scheduled.isClaimableAt(due.minusNanos(1000))).isFalse();
        Job claimed = scheduled.claim(due, "worker-2", Duration.ofSeconds(10));

        assertThat(claimed.history()).containsExactly(
                scheduled.history().getFirst(),
                new StateChange.Enqueued(due, "scheduled time reached"),
                new StateChange.Processing(due, "worker-2", 1));
    }

    @Test
    void claimRecordsWhyAnExpiredLeaseWasTakenOver() {
        Job processing = jobIn(PROCESSING);
        Instant expiry = LEASE.expiresAt();

        assertThat(processing.isClaimableAt(expiry.minusNanos(1000))).isFalse();
        Job claimed = processing.claim(expiry, "worker-2", Duration.ofSeconds(10));

        assertThat(claimed.history().subList(2, 4)).containsExactly(
                new StateChange.Enqueued(expiry, "lease expired"),
                new StateChange.Processing(expiry, "worker-2", 2));
        assertThat(claimed.lease().owner()).isEqualTo("worker-2");
    }

    @Test
    void claimRefusesAJobThatIsNotClaimable() {
        for (JobState state : List.of(SUCCEEDED, FAILED, DELETED)) {
            assertThatThrownBy(() -> jobIn(state).claim(T2, "worker-2", Duration.ofSeconds(10)))
                    .as(state.name())
                    .isInstanceOf(IllegalStateException.class);
        }
        assertThatThrownBy(() -> jobIn(PROCESSING).claim(T1, "worker-2", Duration.ofSeconds(10)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> jobIn(ENQUEUED).claim(T1, "worker-2", Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void releaseRequeuesAProcessingJobAndTakesBackItsAttempt() {
        Job processing = jobIn(PROCESSING);

        Job released = processing.release(T1, "server stopped");

        assertThat(released.current()).isEqualTo(new StateChange.Enqueued(T1, "server stopped"));
        assertThat(released.lease()).isNull();
        assertThat(released.attempt()).isZero();
        Job reclaimed = released.claim(T2, "worker-2", Duration.ofSeconds(10));
        assertThat(reclaimed.attempt()).isEqualTo(1);
        assertThat(List.of(jobIn(ENQUEUED).run(), processing.run(), released.run(), reclaimed.run()))
                .containsExactly(0, 1, 1, 2);
        for (JobState state : List.of(SCHEDULED, ENQUEUED, SUCCEEDED, FAILED, DELETED)) {
            assertThatThrownBy(() -> jobIn(state).release(T1, "server stopped"))
                    .as(state.name())
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void renewLeaseChangesOnlyTheExpiry() {
        Job processing = jobIn(PROCESSING);

        Job renewed = processing.renewLease(T2.plusSeconds(60));

        assertThat(renewed.lease()).isEqualTo(new Lease("worker-1", T2.plusSeconds(60)));
        assertThat(renewed.history()).isEqualTo(processing.history());
        assertThat(renewed.version()).isEqualTo(processing.version());
        assertThatThrownBy(() -> jobIn(ENQUEUED).renewLease(T2)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void timestampsAreKeptToTheMicrosecond() {
        Instant precise = Instant.parse("2026-12-21T10:00:00.123456789Z");
        Job job = Job.scheduled(descriptor(), precise).enqueue(precise, "now");

        assertThat(job.history().getFirst()).isEqualTo(
                new StateChange.Scheduled(T0, Instant.parse("2026-12-21T10:00:00.123456Z"), "created"));
        assertThat(job.current().at()).isEqualTo(Instant.parse("2026-12-21T10:00:00.123456Z"));
        assertThat(new Lease("w", precise).expiresAt()).isEqualTo(Instant.parse("2026-12-21T10:00:00.123456Z"));
    }

    @Test
    void theConstructorRefusesAnImpossibleJob() {
        JobDescriptor descriptor = descriptor();
        var created = new StateChange.Enqueued(T0, "created");
        var processing = new StateChange.Processing(T0, "worker-1", 1);

        assertThatThrownBy(() -> new Job(descriptor, 0, 0, List.of(), null))
                .hasMessageContaining("empty history");
        assertThatThrownBy(() -> new Job(descriptor, 0, 1, List.of(processing), LEASE))
                .hasMessageContaining("cannot start in state PROCESSING");
        assertThatThrownBy(() -> new Job(descriptor, 0, 0, List.of(created, new StateChange.Succeeded(T1)), null))
                .hasMessageContaining("illegally from ENQUEUED to SUCCEEDED");
        assertThatThrownBy(() -> new Job(descriptor, 0, 1, List.of(created, processing), null))
                .hasMessageContaining("lease");
        assertThatThrownBy(() -> new Job(descriptor, 0, 0, List.of(created), LEASE))
                .hasMessageContaining("lease");
        assertThatThrownBy(() -> new Job(descriptor, 0, 0, List.of(created, processing), LEASE))
                .hasMessageContaining("attempt");
        assertThatThrownBy(() -> new Job(descriptor, -1, 0, List.of(created), null))
                .hasMessageContaining("version");
        assertThatThrownBy(() -> new Job(descriptor, 0, -1, List.of(created), null))
                .hasMessageContaining("attempt");
    }

    @Test
    void historyIsImmutable() {
        var history = new ArrayList<StateChange>(List.of(new StateChange.Enqueued(T0, "created")));
        Job job = new Job(descriptor(), 0, 0, history, null);
        history.add(new StateChange.Deleted(T1, "sneaky"));

        assertThat(job.history()).hasSize(1);
        assertThatThrownBy(() -> job.history().add(new StateChange.Deleted(T1, "sneaky")))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void failureDescribesAJavaException() {
        JobFailure failure = JobFailure.of(new IllegalStateException("broken"));

        assertThat(failure.type()).isEqualTo("java.lang.IllegalStateException");
        assertThat(failure.message()).isEqualTo("broken");
        assertThat(failure.details()).contains("JobTest.failureDescribesAJavaException");
        assertThat(JobFailure.of(new RuntimeException()).message()).isEmpty();
    }

    private record Pair(JobState from, JobState to) {
        Arguments arguments() {
            return Arguments.of(from, to);
        }
    }

    private static Stream<Pair> everyPair() {
        return Stream.of(JobState.values())
                .flatMap(from -> Stream.of(JobState.values()).map(to -> new Pair(from, to)));
    }
}
