package io.github.kigsmtua.milau.core.job;

import static io.github.kigsmtua.milau.core.job.JobState.DELETED;
import static io.github.kigsmtua.milau.core.job.JobState.ENQUEUED;
import static io.github.kigsmtua.milau.core.job.JobState.FAILED;
import static io.github.kigsmtua.milau.core.job.JobState.PROCESSING;
import static io.github.kigsmtua.milau.core.job.JobState.SCHEDULED;
import static io.github.kigsmtua.milau.core.job.JobState.SUCCEEDED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.Test;

class JobStateTest {

    /** The transition table of docs/job-states.md, written out independently of the code. */
    static final Map<JobState, Set<JobState>> EXPECTED = Map.of(
            SCHEDULED, EnumSet.of(SCHEDULED, ENQUEUED, DELETED),
            ENQUEUED, EnumSet.of(SCHEDULED, PROCESSING, DELETED),
            PROCESSING, EnumSet.of(SCHEDULED, ENQUEUED, SUCCEEDED, FAILED, DELETED),
            SUCCEEDED, EnumSet.of(SCHEDULED, ENQUEUED, DELETED),
            FAILED, EnumSet.of(SCHEDULED, ENQUEUED, DELETED),
            DELETED, EnumSet.of(SCHEDULED, ENQUEUED));

    static Stream<Arguments> everyPairOfStates() {
        return Stream.of(JobState.values())
                .flatMap(from -> Stream.of(JobState.values()).map(to -> Arguments.of(from, to)));
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("everyPairOfStates")
    void canTransitionToMatchesTheDocumentedTable(JobState from, JobState to) {
        assertThat(from.canTransitionTo(to)).isEqualTo(EXPECTED.get(from).contains(to));
    }

    @Test
    void allowedTransitionsMatchTheDocumentedTable() {
        for (JobState state : JobState.values()) {
            assertThat(state.allowedTransitions()).as(state.name()).isEqualTo(EXPECTED.get(state));
        }
    }

    @Test
    void allowedTransitionsAreUnmodifiable() {
        assertThatThrownBy(() -> SUCCEEDED.allowedTransitions().add(PROCESSING))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void onlyProcessingLeadsToSucceededOrFailed() {
        for (JobState state : JobState.values()) {
            assertThat(state.canTransitionTo(SUCCEEDED)).isEqualTo(state == PROCESSING);
            assertThat(state.canTransitionTo(FAILED)).isEqualTo(state == PROCESSING);
        }
    }

    @Test
    void onlyEnqueuedLeadsToProcessing() {
        for (JobState state : JobState.values()) {
            assertThat(state.canTransitionTo(PROCESSING)).isEqualTo(state == ENQUEUED);
        }
    }

    @Test
    void jobsStartScheduledOrEnqueued() {
        assertThat(EnumSet.allOf(JobState.class).stream().filter(JobState::isInitial))
                .containsExactly(SCHEDULED, ENQUEUED);
    }
}
