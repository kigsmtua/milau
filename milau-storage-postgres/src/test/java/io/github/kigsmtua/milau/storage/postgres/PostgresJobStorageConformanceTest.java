package io.github.kigsmtua.milau.storage.postgres;

import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.RecurringJobStorage;
import io.github.kigsmtua.milau.testing.storage.RecurringJobStorageConformanceTest;
import java.time.Clock;

/**
 * Runs the storage conformance suites, for jobs and recurring jobs, against PostgreSQL in a
 * container. Each test gets a fresh schema, migrated on startup, and drops it afterwards.
 */
abstract class PostgresJobStorageConformanceTest extends RecurringJobStorageConformanceTest {

    /** The database the suite runs against. */
    abstract PostgresTestDatabase database();

    @Override
    protected RecurringJobStorage createStorage(Clock clock) {
        return PostgresJobStorage.builder(database().dataSource())
                .schema(PostgresTestDatabase.newSchemaName())
                .clock(clock)
                .build();
    }

    @Override
    protected void destroyStorage(JobStorage storage) throws Exception {
        database().dropSchema(((PostgresJobStorage) storage).schema());
    }
}
