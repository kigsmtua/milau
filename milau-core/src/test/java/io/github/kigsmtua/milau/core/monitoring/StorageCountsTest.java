package io.github.kigsmtua.milau.core.monitoring;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobDescriptor;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import io.github.kigsmtua.milau.testing.server.FaultyJobStorage;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class StorageCountsTest {

    private final InMemoryJobStorage memory = new InMemoryJobStorage();
    private final FaultyJobStorage storage = new FaultyJobStorage(memory);
    private final AtomicLong nanos = new AtomicLong();
    private final StorageCounts counts = new StorageCounts(storage, Duration.ofSeconds(10), nanos::get);

    @Test
    void readsStorageInTheBackgroundAtMostOncePerInterval() {
        assertThat(counts.latest()).isEmpty();
        await(() -> jobs(JobState.ENQUEUED) == 0);
        assertThat(counts.latest().orElseThrow().servers()).isZero();

        enqueue();
        nanos.addAndGet(Duration.ofSeconds(9).toNanos());
        assertThat(jobs(JobState.ENQUEUED)).isZero();

        nanos.addAndGet(Duration.ofSeconds(1).toNanos());
        await(() -> jobs(JobState.ENQUEUED) == 1);
        assertThat(jobs(JobState.SUCCEEDED)).isZero();
    }

    @Test
    void keepsThePreviousCountsWhileStorageDoesNotAnswer() {
        enqueue();
        await(() -> jobs(JobState.ENQUEUED) == 1);

        storage.down();
        enqueue();
        nanos.addAndGet(Duration.ofSeconds(10).toNanos());
        for (int i = 0; i < 20; i++) {
            assertThat(jobs(JobState.ENQUEUED)).isEqualTo(1);
        }

        storage.up();
        await(() -> {
            nanos.addAndGet(Duration.ofSeconds(10).toNanos());
            return jobs(JobState.ENQUEUED) == 2;
        });
    }

    /** The latest count, or -1 before the first read. */
    private long jobs(JobState state) {
        return counts.latest().map(snapshot -> snapshot.jobs().get(state)).orElse(-1L);
    }

    private void enqueue() {
        memory.create(Job.enqueued(new JobDescriptor(JobId.newId(), "test.count", "default", "count", "{}",
                List.of(), Map.of(), 0, Instant.now())));
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("condition not met within 20 seconds");
            }
            Thread.onSpinWait();
        }
    }
}
