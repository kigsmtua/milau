package io.github.kigsmtua.milau.core.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class JobIdTest {

    /**
     * A fixed clock a second ahead of every id this JVM has made. Ids are strictly increasing per
     * JVM, so an id made from a clock behind an earlier id carries that id's time instead: a fixed
     * instant would break as soon as real time passed it.
     */
    private static final Clock FIXED = Clock.fixed(
            JobId.newId().timestamp().plusSeconds(1).plusMillis(123), ZoneOffset.UTC);

    @Test
    void newIdIsAVersion7UuidWithTheRfcVariant() {
        UUID uuid = JobId.newId().value();

        assertThat(uuid.version()).isEqualTo(7);
        assertThat(uuid.variant()).isEqualTo(2);
    }

    @Test
    void newIdCarriesTheClocksMillisecond() {
        assertThat(JobId.newId(FIXED).timestamp()).isEqualTo(FIXED.instant());
    }

    @Test
    void idsFromOneMillisecondAreDistinctAndIncreasing() {
        List<JobId> ids = new ArrayList<>();
        for (int i = 0; i < 10_000; i++) {
            ids.add(JobId.newId(FIXED));
        }

        assertThat(ids).isSorted().doesNotHaveDuplicates();
        assertThat(ids.getFirst().timestamp()).isEqualTo(FIXED.instant());
    }

    @Test
    void idsMadeConcurrentlyAreUnique() throws Exception {
        var ids = ConcurrentHashMap.<JobId>newKeySet();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            IntStream.range(0, 50).forEach(task -> executor.submit(() -> {
                for (int i = 0; i < 1_000; i++) {
                    ids.add(JobId.newId());
                }
            }));
        }

        assertThat(ids).hasSize(50_000);
    }

    @Test
    void ordersAsUnsigned128BitNumbers() {
        JobId low = JobId.parse("01000000-0000-7000-8000-000000000000");
        JobId high = JobId.parse("ff000000-0000-7000-8000-000000000000");

        assertThat(low).isLessThan(high);
        assertThat(high.compareTo(low)).isPositive();
    }

    @Test
    void parsesAndPrintsTheCanonicalForm() {
        JobId id = JobId.newId();

        assertThat(JobId.parse(id.toString())).isEqualTo(id);
        assertThat(id.toString()).isEqualTo(id.value().toString());
    }

    @Test
    void refusesUuidsThatAreNotVersion7() {
        assertThatThrownBy(() -> new JobId(UUID.randomUUID())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> JobId.parse("01000000-0000-7000-c000-000000000000"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JobId(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void refusesTimestampsOutsideTheUuidV7Range() {
        assertThatThrownBy(() -> UuidV7.next(-1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> UuidV7.next(1L << 48)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new HashSet<>(List.of(UuidV7.next(0), UuidV7.next(0)))).hasSize(2);
    }
}
