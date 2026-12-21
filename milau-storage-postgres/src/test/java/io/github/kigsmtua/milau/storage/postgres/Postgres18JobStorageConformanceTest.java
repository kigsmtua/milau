package io.github.kigsmtua.milau.storage.postgres;

/** The conformance suite on PostgreSQL 18, the newest release. */
class Postgres18JobStorageConformanceTest extends PostgresJobStorageConformanceTest {

    @Override
    PostgresTestDatabase database() {
        return PostgresTestDatabase.POSTGRES_18;
    }
}
