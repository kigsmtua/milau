package io.github.kigsmtua.milau.storage.postgres;

/** The conformance suite on PostgreSQL 16, the oldest version Milau supports. */
class Postgres16JobStorageConformanceTest extends PostgresJobStorageConformanceTest {

    @Override
    PostgresTestDatabase database() {
        return PostgresTestDatabase.POSTGRES_16;
    }
}
