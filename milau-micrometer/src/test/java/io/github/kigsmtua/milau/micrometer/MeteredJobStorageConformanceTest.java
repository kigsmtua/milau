package io.github.kigsmtua.milau.micrometer;

import io.github.kigsmtua.milau.core.storage.RecurringJobStorage;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import io.github.kigsmtua.milau.testing.storage.RecurringJobStorageConformanceTest;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;

/** Measuring a storage must not change what it does. */
class MeteredJobStorageConformanceTest extends RecurringJobStorageConformanceTest {

    @Override
    protected RecurringJobStorage createStorage(Clock clock) {
        var storage = new InMemoryJobStorage(clock);
        var metrics = new MilauMetrics(storage);
        metrics.bindTo(new SimpleMeterRegistry());
        return metrics.instrument(storage);
    }
}
