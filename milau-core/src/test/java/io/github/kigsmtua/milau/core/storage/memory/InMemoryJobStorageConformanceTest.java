package io.github.kigsmtua.milau.core.storage.memory;

import io.github.kigsmtua.milau.core.storage.RecurringJobStorage;
import io.github.kigsmtua.milau.testing.storage.RecurringJobStorageConformanceTest;
import java.time.Clock;

class InMemoryJobStorageConformanceTest extends RecurringJobStorageConformanceTest {

    @Override
    protected RecurringJobStorage createStorage(Clock clock) {
        return new InMemoryJobStorage(clock);
    }
}
