package io.github.kigsmtua.milau.storage.redis;

import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.RecurringJobStorage;
import io.github.kigsmtua.milau.testing.storage.RecurringJobStorageConformanceTest;
import java.time.Clock;

/**
 * Runs the storage conformance suites, for jobs and recurring jobs, against Redis in a container.
 * Each test gets a key prefix of its own and deletes its keys afterwards.
 */
abstract class RedisJobStorageConformanceTest extends RecurringJobStorageConformanceTest {

    /** The server the suite runs against. */
    abstract RedisTestServer server();

    @Override
    protected RecurringJobStorage createStorage(Clock clock) {
        return RedisJobStorage.builder(server().client())
                .keyPrefix(RedisTestServer.newPrefix())
                .clock(clock)
                .build();
    }

    @Override
    protected void destroyStorage(JobStorage storage) {
        server().deleteKeys(((RedisJobStorage) storage).keyPrefix());
    }
}
