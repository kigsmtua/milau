package io.github.kigsmtua.milau.storage.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.client.JobClient;
import io.github.kigsmtua.milau.core.client.JobRequest;
import io.github.kigsmtua.milau.core.client.JobType;
import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobDescriptor;
import io.github.kigsmtua.milau.core.job.JobFailure;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.recurring.MissedRunPolicy;
import io.github.kigsmtua.milau.core.recurring.RecurringJob;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import io.github.kigsmtua.milau.core.storage.ClaimRequest;
import io.github.kigsmtua.milau.core.storage.JobAlreadyExistsException;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.JobStorageException;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.testing.MutableClock;
import io.github.kigsmtua.milau.testing.TestJobs;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** What the PostgreSQL provider does beyond the conformance suite. */
class PostgresJobStorageTest {

    private static final PostgresTestDatabase DATABASE = PostgresTestDatabase.POSTGRES_16;
    private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");
    private static final String QUEUE = "postgres-test";
    private static final Duration LEASE = Duration.ofSeconds(30);

    private final MutableClock clock = new MutableClock(START);
    private final List<String> schemas = new ArrayList<>();
    private DataSource dataSource;

    @BeforeEach
    void connect() {
        dataSource = DATABASE.dataSource();
    }

    @AfterEach
    void dropSchemas() throws SQLException {
        for (String schema : schemas) {
            DATABASE.dropSchema(schema);
        }
    }

    private String newSchema() {
        String schema = PostgresTestDatabase.newSchemaName();
        schemas.add(schema);
        return schema;
    }

    private PostgresJobStorage storage(String schema) {
        return PostgresJobStorage.builder(dataSource).schema(schema).clock(clock).build();
    }

    @Nested
    class Migrations {

        @Test
        void startupCreatesTheSchemaAndRecordsEachMigrationOnce() throws SQLException {
            String schema = newSchema();

            storage(schema);
            storage(schema);

            assertThat(appliedMigrations(schema)).containsExactly(
                    Map.entry(1, SchemaMigrations.MIGRATIONS.get(0).checksum()),
                    Map.entry(2, SchemaMigrations.MIGRATIONS.get(1).checksum()),
                    Map.entry(3, SchemaMigrations.MIGRATIONS.get(2).checksum()),
                    Map.entry(4, SchemaMigrations.MIGRATIONS.get(3).checksum()));
            assertThat(tables(schema)).containsExactlyInAnyOrder(
                    "milau_jobs", "milau_servers", "milau_master", "milau_recurring_jobs", "milau_recurring_runs",
                    "milau_job_output", "milau_job_logs", "milau_schema_migrations");
        }

        @Test
        void nodesStartingAtOnceApplyEachMigrationExactlyOnce() throws Exception {
            String schema = newSchema();
            int nodes = 12;
            var start = new CountDownLatch(1);

            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var startups = new ArrayList<Future<PostgresJobStorage>>();
                for (int i = 0; i < nodes; i++) {
                    startups.add(executor.submit(() -> {
                        start.await();
                        return storage(schema);
                    }));
                }
                start.countDown();
                for (Future<PostgresJobStorage> startup : startups) {
                    assertThat(startup.get(60, TimeUnit.SECONDS).schema()).isEqualTo(schema);
                }
            }

            assertThat(appliedMigrations(schema)).hasSize(SchemaMigrations.MIGRATIONS.size());
        }

        @Test
        void startupRefusesAMigrationThatChangedAfterItWasApplied() throws SQLException {
            String schema = newSchema();
            storage(schema);
            execute("update " + schema + ".milau_schema_migrations set checksum = 'edited'");

            assertThatThrownBy(() -> storage(schema))
                    .isInstanceOf(JobStorageException.class)
                    .hasMessageContaining("V1__create_jobs.sql")
                    .hasMessageContaining("changed after it was applied");
        }

        @Test
        void migrationsANewerVersionAppliedAreLeftAlone() throws SQLException {
            String schema = newSchema();
            storage(schema);
            execute("insert into " + schema + ".milau_schema_migrations (version, description, checksum) "
                    + "values (999, 'from a newer Milau', 'whatever')");

            JobStorage storage = storage(schema);

            assertThat(storage.create(TestJobs.enqueued(QUEUE, clock)).version()).isEqualTo(1);
        }

        @Test
        void withoutApplyingMigrationsStartupOnlyChecksTheSchemaIsUpToDate() {
            String schema = newSchema();
            var unmigrated = PostgresJobStorage.builder(dataSource).schema(schema).applyMigrations(false);

            assertThatThrownBy(unmigrated::build)
                    .isInstanceOf(JobStorageException.class)
                    .hasMessageContaining("has no Milau tables");

            storage(schema);
            assertThat(unmigrated.build().schema()).isEqualTo(schema);
        }

        @Test
        void startupReportsAMissingMigrationWhenNotApplyingThem() throws SQLException {
            String schema = newSchema();
            storage(schema);
            execute("delete from " + schema + ".milau_schema_migrations");

            assertThatThrownBy(() -> PostgresJobStorage.builder(dataSource).schema(schema)
                            .applyMigrations(false).build())
                    .isInstanceOf(JobStorageException.class)
                    .hasMessageContaining("lacks migration V1__create_jobs.sql");
        }

        @Test
        void everyMigrationIsOnTheClasspathAndNumberedWithoutGaps() {
            for (int i = 0; i < SchemaMigrations.MIGRATIONS.size(); i++) {
                SchemaMigrations.Migration migration = SchemaMigrations.MIGRATIONS.get(i);
                assertThat(migration.version()).isEqualTo(i + 1);
                assertThat(migration.file()).startsWith("V" + migration.version() + "__").endsWith(".sql");
                assertThat(migration.sql()).isNotBlank();
            }
        }

        @Test
        void everyQueryCanUseItsIndex() throws SQLException {
            String schema = newSchema();
            storage(schema);
            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                try (var statement = connection.createStatement()) {
                    // An empty table is cheapest to scan; forbid that to see which index fits.
                    statement.execute("set local enable_seqscan = off");
                    assertThat(plan(statement, "select * from " + schema + ".milau_jobs where queue = 'q' "
                            + "and ready_at <= now() order by ready_at, id limit 10 for update skip locked"))
                            .contains("milau_jobs_claim_idx");
                    assertThat(plan(statement, "select * from " + schema + ".milau_jobs "
                            + "where state = 'FAILED' order by id limit 10 offset 20"))
                            .contains("milau_jobs_state_idx");
                    assertThat(plan(statement, "select * from " + schema + ".milau_jobs "
                            + "where lease_expires_at <= now() order by lease_expires_at, id limit 10"))
                            .contains("milau_jobs_lease_idx");
                    assertThat(plan(statement, "select id from " + schema + ".milau_jobs "
                            + "where state = 'SUCCEEDED' and updated_at <= now() order by updated_at limit 10"))
                            .contains("milau_jobs_retention_idx");
                } finally {
                    connection.rollback();
                }
            }
        }

        private static String plan(Statement statement, String query) throws SQLException {
            var plan = new StringBuilder();
            try (var rows = statement.executeQuery("explain " + query)) {
                while (rows.next()) {
                    plan.append(rows.getString(1)).append('\n');
                }
            }
            return plan.toString();
        }
    }

    @Nested
    class Configuration {

        @Test
        void theSchemaMustBeAPlainLowercaseIdentifier() {
            var builder = PostgresJobStorage.builder(dataSource);

            for (String bad : List.of("", "Milau", "milau-jobs", "1milau", "milau;drop", "a".repeat(64))) {
                assertThatThrownBy(() -> builder.schema(bad))
                        .as(bad)
                        .isInstanceOf(IllegalArgumentException.class);
            }
        }

        @Test
        void aSchemaNamedAfterAnSqlKeywordWorks() throws SQLException {
            schemas.add("order");
            JobStorage storage = storage("order");

            Job job = storage.create(TestJobs.enqueued(QUEUE, clock));

            assertThat(storage.find(job.id())).contains(job);
        }

        @Test
        void aPoolThatHandsOutConnectionsWithAutoCommitOffStillCommitsEveryOperation() throws SQLException {
            String schema = newSchema();
            try (var pool = DATABASE.newPool(2, config -> config.setAutoCommit(false))) {
                JobStorage storage = PostgresJobStorage.builder(pool).schema(schema).clock(clock).build();

                Job job = storage.create(TestJobs.enqueued(QUEUE, clock));
                Job claimed = storage.claim(new ClaimRequest(QUEUE, "worker-1", 1, LEASE)).getFirst();

                assertThat(storage(schema).find(job.id())).contains(claimed);
            }
        }

        @Test
        void aRowThatCannotBeReadIsReportedAsAStorageError() throws SQLException {
            String schema = newSchema();
            JobStorage storage = storage(schema);
            Job job = storage.create(TestJobs.enqueued(QUEUE, clock));
            execute("update " + schema + ".milau_jobs set history = '{}'");

            assertThatThrownBy(() -> storage.find(job.id()))
                    .isInstanceOf(JobStorageException.class)
                    .hasMessageContaining(job.id().toString());
        }
    }

    @Nested
    class RoundTrip {

        @Test
        void everyStringSurvivesStorageExactly() {
            JobStorage storage = storage(newSchema());
            String awkward = "nul \u0000, quote \", backslash \\, emoji \uD83D\uDE80, newline \n";
            var descriptor = new JobDescriptor(
                    JobId.newId(clock),
                    "round-trip",
                    QUEUE,
                    "naïve name ☃",
                    "{ \"spaced\" : [ 1, 2.50, 3e2 ], \"text\": \"\\u0000\" }",
                    List.of("label one", "ラベル"),
                    Map.of("awkward", awkward, "empty", ""),
                    7,
                    clock.instant());
            Job created = storage.create(Job.enqueued(descriptor));

            Job claimed = storage.claim(new ClaimRequest(QUEUE, "worker ✓", 1, LEASE)).getFirst();
            Job failed = storage.fail(claimed, new JobFailure("x.Boom", awkward, awkward));
            Job rescheduled = storage.reschedule(failed, START.plusNanos(1_000), awkward);

            assertThat(storage.find(created.id())).contains(rescheduled);
            assertThat(rescheduled.descriptor()).isEqualTo(descriptor);
        }

        @Test
        void timestampsKeepTheirMicroseconds() {
            clock.set(Instant.parse("2026-06-30T23:59:59.123456Z"));
            JobStorage storage = storage(newSchema());

            Instant due = Instant.parse("2027-01-01T00:00:00.000001Z");
            Job job = storage.create(TestJobs.scheduled(QUEUE, clock, due));

            assertThat(storage.find(job.id())).contains(job);
            assertThat(job.createdAt()).isEqualTo(Instant.parse("2026-06-30T23:59:59.123456Z"));
        }

        @Test
        void aClaimLessThanAMicrosecondBeforeAJobIsDueLeavesItForLater() {
            JobStorage storage = storage(newSchema());
            Instant due = START.plusSeconds(60);
            Job job = storage.create(TestJobs.scheduled(QUEUE, clock, due));

            clock.set(due.minusNanos(400));
            assertThat(storage.claim(new ClaimRequest(QUEUE, "worker-1", 10, LEASE))).isEmpty();

            clock.set(due);
            assertThat(storage.claim(new ClaimRequest(QUEUE, "worker-1", 10, LEASE)))
                    .extracting(Job::id)
                    .containsExactly(job.id());
        }
    }

    @Nested
    class RecurringJobs {

        @Test
        void aDueRecurringJobThatCannotBeReadDoesNotHideTheOthers() throws SQLException {
            String schema = newSchema();
            PostgresJobStorage storage = storage(schema);
            for (String id : List.of("a-first", "b-unknown-zone", "c-bad-schedule", "d-last")) {
                storage.saveRecurringJob(new RecurringJobDefinition(id, Schedule.cron("0 * * * *", ZoneId.of("UTC")),
                        "test.recurring", QUEUE, id, "{}", List.of(), Map.of(), 0, MissedRunPolicy.RUN_ONCE));
            }
            execute("update " + schema + ".milau_recurring_jobs set zone = 'Mars/Olympus_Mons' where id = 'b-unknown-zone'");
            execute("update " + schema + ".milau_recurring_jobs set schedule = 'not a schedule' where id = 'c-bad-schedule'");

            List<RecurringJob> due = storage.findDueRecurringJobs(START.plus(Duration.ofHours(1)), 10);

            assertThat(due).extracting(RecurringJob::id).containsExactly("a-first", "d-last");
        }

        @Test
        void unreadableRowsThatFillTheLimitDoNotHideTheDueJobsBehindThem() throws SQLException {
            String schema = newSchema();
            PostgresJobStorage storage = storage(schema);
            for (String id : List.of("a-bad", "b-bad", "c-bad", "d-good", "e-good", "f-good")) {
                storage.saveRecurringJob(new RecurringJobDefinition(id, Schedule.cron("0 * * * *", ZoneId.of("UTC")),
                        "test.recurring", QUEUE, id, "{}", List.of(), Map.of(), 0, MissedRunPolicy.RUN_ONCE));
            }
            execute("update " + schema + ".milau_recurring_jobs set zone = 'Mars/Olympus_Mons' where id like '%-bad'");
            Instant dueBy = START.plus(Duration.ofHours(1));

            assertThat(storage.findDueRecurringJobs(dueBy, 2)).extracting(RecurringJob::id)
                    .containsExactly("d-good", "e-good");
            assertThat(storage.findDueRecurringJobs(dueBy, 3)).extracting(RecurringJob::id)
                    .containsExactly("d-good", "e-good", "f-good");
            assertThat(storage.findDueRecurringJobs(dueBy, 10)).extracting(RecurringJob::id)
                    .containsExactly("d-good", "e-good", "f-good");
        }
    }

    @Nested
    class Transactional {

        private PostgresJobStorage storage;

        @BeforeEach
        void createStorage() {
            storage = storage(newSchema());
        }

        @Test
        void aJobCreatedInTheCallersTransactionAppearsWhenItCommits() throws SQLException {
            JobId id;
            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                id = new JobClient(storage.transactional(connection), new JacksonJsonMapper(), clock)
                        .enqueue(new SendReceipt(42));

                assertThat(storage.find(id)).as("not visible before commit").isEmpty();
                assertThat(storage.transactional(connection).find(id)).as("visible to its own transaction")
                        .isPresent();
                connection.commit();
            }

            Job job = storage.find(id).orElseThrow();
            assertThat(job.state()).isEqualTo(JobState.ENQUEUED);
            assertThat(job.args()).isEqualTo("{\"orderId\":42}");
        }

        @Test
        void aJobCreatedInTheCallersTransactionDisappearsWhenItRollsBack() throws SQLException {
            Job job = TestJobs.enqueued(QUEUE, clock);
            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                storage.transactional(connection).create(job);
                connection.rollback();
            }

            assertThat(storage.find(job.id())).isEmpty();
            assertThat(storage.claim(new ClaimRequest(QUEUE, "worker-1", 10, LEASE))).isEmpty();
        }

        @Test
        void aTakenIdDoesNotAbortTheCallersTransaction() throws SQLException {
            Job existing = storage.create(TestJobs.enqueued(QUEUE, clock));
            Job other = TestJobs.enqueued(QUEUE, clock);
            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                JobStorage view = storage.transactional(connection);

                assertThatThrownBy(() -> view.create(existing.withVersion(0)))
                        .isInstanceOf(JobAlreadyExistsException.class);
                view.create(other);
                connection.commit();
            }

            assertThat(storage.find(other.id())).isPresent();
        }

        @Test
        void aBatchWithATakenIdLeavesTheCallersTransactionAsItWas() throws SQLException {
            Job existing = storage.create(TestJobs.enqueued(QUEUE, clock));
            Job before = TestJobs.enqueued(QUEUE, clock);
            Job fresh = TestJobs.enqueued(QUEUE, clock);
            Job after = TestJobs.enqueued(QUEUE, clock);
            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                JobStorage view = storage.transactional(connection);
                view.create(before);

                assertThatThrownBy(() -> view.createAll(List.of(fresh, existing.withVersion(0))))
                        .isInstanceOf(JobAlreadyExistsException.class);
                view.createAll(List.of(after));
                connection.commit();
            }

            assertThat(storage.find(before.id())).as("written before the batch").isPresent();
            assertThat(storage.find(fresh.id())).as("rolled back with the batch").isEmpty();
            assertThat(storage.find(after.id())).as("written after the batch").isPresent();
        }

        @Test
        void aBatchCreatedInTheCallersTransactionCommitsWithIt() throws SQLException {
            List<Job> jobs = List.of(TestJobs.enqueued(QUEUE, clock), TestJobs.enqueued(QUEUE, clock));
            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                storage.transactional(connection).createAll(jobs);
                assertThat(storage.find(jobs.getFirst().id())).as("not visible before commit").isEmpty();
                connection.rollback();
            }

            assertThat(storage.find(jobs.getFirst().id())).isEmpty();
            assertThat(storage.find(jobs.getLast().id())).isEmpty();
        }

        @Test
        void onAnAutoCommitConnectionEachOperationCommitsOnItsOwn() throws SQLException {
            try (Connection connection = dataSource.getConnection()) {
                assertThat(connection.getAutoCommit()).isTrue();
                JobStorage view = storage.transactional(connection);

                Job job = view.create(TestJobs.enqueued(QUEUE, clock));
                assertThat(storage.find(job.id())).contains(job);

                Job claimed = view.claim(new ClaimRequest(QUEUE, "worker-1", 1, LEASE)).getFirst();
                assertThat(storage.find(job.id())).contains(claimed);
                assertThat(connection.getAutoCommit()).as("auto-commit restored after the claim").isTrue();

                Job done = view.complete(claimed);
                assertThat(storage.find(job.id())).contains(done);
            }
        }

        @Test
        void aClaimInsideTheCallersTransactionLocksItsJobsUntilItEndsWithoutBlockingOtherClaimers()
                throws Exception {
            Job first = storage.create(TestJobs.enqueued(QUEUE, clock));
            clock.advance(Duration.ofMillis(1));
            Job second = storage.create(TestJobs.enqueued(QUEUE, clock));

            try (Connection connection = dataSource.getConnection();
                    ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
                connection.setAutoCommit(false);
                List<Job> held = storage.transactional(connection)
                        .claim(new ClaimRequest(QUEUE, "in-transaction", 1, LEASE));
                assertThat(held).extracting(Job::id).containsExactly(first.id());

                // Another claimer skips the locked job instead of waiting for the transaction.
                List<Job> others = executor
                        .submit(() -> storage.claim(new ClaimRequest(QUEUE, "elsewhere", 10, LEASE)))
                        .get(10, TimeUnit.SECONDS);
                assertThat(others).extracting(Job::id).containsExactly(second.id());

                connection.rollback();
            }

            List<Job> retaken = storage.claim(new ClaimRequest(QUEUE, "after-rollback", 10, LEASE));
            assertThat(retaken).extracting(Job::id).containsExactly(first.id());
            assertThat(retaken.getFirst().attempt()).isEqualTo(1);
        }

        @Test
        void writesInTheCallersTransactionStayInvisibleUntilItCommits() throws SQLException {
            Job job = storage.create(TestJobs.enqueued(QUEUE, clock));
            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                Job deleted = storage.transactional(connection).delete(job, "in a transaction");

                assertThat(storage.find(job.id())).contains(job);
                connection.commit();
                assertThat(storage.find(job.id())).contains(deleted);
            }
            assertThat(storage.findByState(JobState.DELETED, PageRequest.first(10)).total()).isEqualTo(1);
        }
    }

    /** A request recorded with an order, for the transactional examples. */
    @JobType("test.send-receipt")
    record SendReceipt(long orderId) implements JobRequest {
    }

    private Map<Integer, String> appliedMigrations(String schema) throws SQLException {
        var applied = new LinkedHashMap<Integer, String>();
        try (Connection connection = dataSource.getConnection();
                var statement = connection.createStatement();
                var rows = statement.executeQuery(
                        "select version, checksum from " + schema + ".milau_schema_migrations order by version")) {
            while (rows.next()) {
                applied.put(rows.getInt(1), rows.getString(2));
            }
        }
        return applied;
    }

    private List<String> tables(String schema) throws SQLException {
        var tables = new ArrayList<String>();
        try (Connection connection = dataSource.getConnection();
                var statement = connection.prepareStatement(
                        "select tablename from pg_tables where schemaname = ?")) {
            statement.setString(1, schema);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    tables.add(rows.getString(1));
                }
            }
        }
        return tables;
    }

    private void execute(String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
