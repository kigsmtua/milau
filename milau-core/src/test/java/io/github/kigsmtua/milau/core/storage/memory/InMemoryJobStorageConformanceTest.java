package io.github.kigsmtua.milau.core.storage.memory;

import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.testing.storage.JobStorageConformanceTest;
import java.time.Clock;

class InMemoryJobStorageConformanceTest extends JobStorageConformanceTest {

    @Override
    protected JobStorage createStorage(Clock clock) {
        return new InMemoryJobStorage(clock);
    }
}
