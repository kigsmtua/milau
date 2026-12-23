package io.github.kigsmtua.milau.storage.postgres;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobConstraints;
import io.github.kigsmtua.milau.core.job.JobFailure;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobLogLine;
import io.github.kigsmtua.milau.core.job.JobProgress;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.json.JobRecordJson;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import io.github.kigsmtua.milau.core.recurring.RecurringJob;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import io.github.kigsmtua.milau.core.storage.ClaimRequest;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.JobStorageException;
import io.github.kigsmtua.milau.core.storage.Page;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.core.storage.RecurringJobStorage;
import io.github.kigsmtua.milau.core.storage.RecurringRun;
import io.github.kigsmtua.milau.core.storage.ScheduledRuns;
import io.github.kigsmtua.milau.core.storage.ServerInfo;
import io.github.kigsmtua.milau.core.storage.ServerStatus;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.UnaryOperator;
import javax.sql.DataSource;

/**
 * A {@link JobStorage} and {@link RecurringJobStorage} that keeps jobs and recurring jobs in
 * PostgreSQL 16 or later.
 *
 * <pre>{@code
 * PostgresJobStorage storage = PostgresJobStorage.builder(dataSource)
 *         .schema("milau")
 *         .build();
 * JobClient client = new JobClient(storage);
 * }</pre>
 *
 * <p>{@link Builder#build()} brings the schema up to date by applying the SQL migrations this module
 * ships, so the tables exist before the first job is stored; see {@link Builder#applyMigrations}.
 *
 * <p>Each operation borrows a connection from the {@link DataSource}, runs in one transaction and
 * returns the connection. Bring a connection pool such as HikariCP: this module depends on none.
 * Claims select the claimable rows with {@code FOR UPDATE SKIP LOCKED}, so concurrent claimers,
 * in one JVM or many, never take the same job and never wait for each other. Every other write is
 * an optimistic update guarded by the job's version. No lock is held across a blocking call in
 * Java, so the provider suits virtual threads.
 *
 * <p>{@link #createAll} stores a batch with multi-row inserts of up to 500 jobs each, all in one
 * transaction. A recurring job's runs are recorded in a table whose primary key is the recurring job
 * id and the slot, so a slot never gets two runs.
 *
 * <p>To create a job in the same transaction as your own writes, use {@link #transactional}.
 *
 * <p>All times, including due times and lease expiry, come from the provider's {@link Clock}, not
 * the database's, so every node should run with a synchronized clock. Thread-safe.
 */
public final class PostgresJobStorage implements RecurringJobStorage {

    private final DataSource dataSource;
    private final String schema;
    private final JobTable table;
    private final JobOutputTable outputs;
    private final ServerTable servers;
    private final RecurringJobTable recurringJobs;

    private PostgresJobStorage(DataSource dataSource, String schema, Clock clock, JsonMapper jsonMapper) {
        this.dataSource = dataSource;
        this.schema = schema;
        var json = new JobRecordJson(jsonMapper);
        this.table = new JobTable(Sql.quoteSchema(schema), clock, json);
        this.outputs = new JobOutputTable(Sql.quoteSchema(schema));
        this.servers = new ServerTable(Sql.quoteSchema(schema), clock);
        this.recurringJobs = new RecurringJobTable(Sql.quoteSchema(schema), clock, json, table);
    }

    /**
     * Starts configuring a provider.
     *
     * @param dataSource where connections come from, normally a connection pool
     * @return a builder with the defaults: schema {@code public}, the system clock, the Jackson JSON
     *     mapper and migrations applied on startup
     */
    public static Builder builder(DataSource dataSource) {
        return new Builder(dataSource);
    }

    /**
     * Returns the schema that holds Milau's tables.
     *
     * @return the schema name
     */
    public String schema() {
        return schema;
    }

    /**
     * Returns a view of this storage that runs every operation on {@code connection}, inside whatever
     * transaction is open on it, so jobs commit or roll back with your own writes:
     *
     * <pre>{@code
     * try (Connection connection = dataSource.getConnection()) {
     *     connection.setAutoCommit(false);
     *     insertOrder(connection, order);
     *     new JobClient(storage.transactional(connection)).enqueue(new SendReceipt(order.id()));
     *     connection.commit(); // the order and the job are stored together, or neither is
     * }
     * }</pre>
     *
     * <p>The view never commits, rolls back or closes the connection, except that on a connection in
     * auto-commit mode each operation commits on its own, and a claim then runs in a short
     * transaction of its own so that it stays atomic. Inside your transaction a claim keeps its jobs
     * locked until you commit. Creating a job whose id is taken throws
     * {@link io.github.kigsmtua.milau.core.storage.JobAlreadyExistsException} without aborting your
     * transaction; {@link JobStorage#createAll} runs under a savepoint, so a batch with a taken id
     * leaves your transaction as it was. Like the connection, the view is for one thread at a time.
     *
     * @param connection an open connection to the same database, normally with auto-commit off
     * @return a storage bound to {@code connection}
     */
    public JobStorage transactional(Connection connection) {
        return new ConnectionJobStorage(Objects.requireNonNull(connection, "connection"));
    }

    @Override
    public Job create(Job job) {
        Objects.requireNonNull(job, "job");
        return withConnection("create job " + job.id(), connection -> table.insert(connection, job));
    }

    @Override
    public List<Job> createAll(List<Job> jobs) {
        Objects.requireNonNull(jobs, "jobs");
        if (jobs.isEmpty()) {
            return List.of();
        }
        return withConnection("create " + jobs.size() + " jobs", connection -> table.insertAll(connection, jobs));
    }

    @Override
    public List<Job> claim(ClaimRequest request) {
        Objects.requireNonNull(request, "request");
        return withConnection("claim jobs from queue " + request.queue(),
                connection -> table.claim(connection, request));
    }

    @Override
    public Job renewLease(Job job, Duration leaseDuration) {
        return write(this::withConnection, job, renewal(leaseDuration));
    }

    @Override
    public Job complete(Job job) {
        return write(this::withConnection, job, stored -> stored.succeed(table.clock().instant()));
    }

    @Override
    public Job fail(Job job, JobFailure failure) {
        return write(this::withConnection, job, failing(failure));
    }

    @Override
    public Job reschedule(Job job, Instant scheduledAt, String reason) {
        return write(this::withConnection, job, rescheduling(scheduledAt, reason));
    }

    @Override
    public Job enqueue(Job job, String reason) {
        return write(this::withConnection, job, enqueuing(reason));
    }

    @Override
    public Job release(Job job, String reason) {
        return write(this::withConnection, job, releasing(reason));
    }

    @Override
    public Job delete(Job job, String reason) {
        return write(this::withConnection, job, deleting(reason));
    }

    @Override
    public Optional<Job> find(JobId id) {
        Objects.requireNonNull(id, "id");
        return withConnection("find job " + id, connection -> table.find(connection, id));
    }

    @Override
    public Page<Job> findByState(JobState state, PageRequest page) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(page, "page");
        return withConnection("find " + state + " jobs", connection -> table.findByState(connection, state, page));
    }

    @Override
    public List<Job> findExpiredLeases(int limit) {
        requireLimit(limit);
        return withConnection("find expired leases", connection -> table.findExpiredLeases(connection, limit));
    }

    @Override
    public int purge(JobState state, Duration olderThan, int limit) {
        requirePurge(state, olderThan, limit);
        return withConnection("purge " + state + " jobs",
                connection -> table.purge(connection, state, table.clock().instant().minus(olderThan), limit));
    }

    @Override
    public void appendLog(JobId id, List<JobLogLine> lines) {
        requireLog(id, lines);
        if (!lines.isEmpty()) {
            withConnection("add to the log of job " + id, connection -> append(connection, id, lines));
        }
    }

    @Override
    public List<JobLogLine> findLog(JobId id, long afterSequence, int limit) {
        Objects.requireNonNull(id, "id");
        requireLimit(limit);
        return withConnection("read the log of job " + id,
                connection -> outputs.findLines(connection, id, afterSequence, limit));
    }

    @Override
    public void saveProgress(JobId id, JobProgress progress) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(progress, "progress");
        withConnection("store the progress of job " + id, connection -> {
            outputs.saveProgress(connection, id, progress);
            return null;
        });
    }

    @Override
    public Optional<JobProgress> findProgress(JobId id) {
        Objects.requireNonNull(id, "id");
        return withConnection("read the progress of job " + id, connection -> outputs.findProgress(connection, id));
    }

    @Override
    public ServerStatus heartbeat(ServerInfo server) {
        Objects.requireNonNull(server, "server");
        return withConnection("record the heartbeat of server " + server.id(),
                connection -> servers.heartbeat(connection, server));
    }

    @Override
    public List<ServerStatus> findServers() {
        return withConnection("find servers", servers::findAll);
    }

    @Override
    public boolean removeServer(String serverId) {
        Objects.requireNonNull(serverId, "serverId");
        return withConnection("remove server " + serverId, connection -> servers.remove(connection, serverId));
    }

    @Override
    public int removeServersSilentFor(Duration timeout) {
        requirePositive(timeout, "timeout");
        return withConnection("remove silent servers", connection -> servers.removeSilentFor(connection, timeout));
    }

    @Override
    public boolean acquireMaster(String serverId, Duration leaseDuration) {
        Objects.requireNonNull(serverId, "serverId");
        requirePositive(leaseDuration, "leaseDuration");
        return withConnection("acquire the master lease for " + serverId,
                connection -> servers.acquireMaster(connection, serverId, leaseDuration));
    }

    @Override
    public void releaseMaster(String serverId) {
        Objects.requireNonNull(serverId, "serverId");
        withConnection("release the master lease of " + serverId, connection -> {
            servers.releaseMaster(connection, serverId);
            return null;
        });
    }

    // ---------------------------------------------------------------- recurring jobs

    @Override
    public RecurringJob saveRecurringJob(RecurringJobDefinition definition) {
        Objects.requireNonNull(definition, "definition");
        return withConnection("save recurring job " + definition.id(),
                connection -> recurringJobs.save(connection, definition));
    }

    @Override
    public Optional<RecurringJob> findRecurringJob(String id) {
        Objects.requireNonNull(id, "id");
        return withConnection("find recurring job " + id, connection -> recurringJobs.find(connection, id));
    }

    @Override
    public Page<RecurringJob> findRecurringJobs(PageRequest page) {
        Objects.requireNonNull(page, "page");
        return withConnection("find recurring jobs", connection -> recurringJobs.findPage(connection, page));
    }

    @Override
    public List<RecurringJob> findDueRecurringJobs(Instant dueBy, int limit) {
        Objects.requireNonNull(dueBy, "dueBy");
        requireLimit(limit);
        return withConnection("find due recurring jobs", connection -> recurringJobs.findDue(connection, dueBy, limit));
    }

    @Override
    public ScheduledRuns scheduleRecurringRuns(RecurringJob recurringJob, List<RecurringRun> runs, Instant nextRunAt) {
        Objects.requireNonNull(recurringJob, "recurringJob");
        return withConnection("schedule recurring job " + recurringJob.id(),
                connection -> recurringJobs.scheduleRuns(connection, recurringJob, runs, nextRunAt));
    }

    @Override
    public boolean deleteRecurringJob(String id) {
        Objects.requireNonNull(id, "id");
        return withConnection("delete recurring job " + id, connection -> recurringJobs.delete(connection, id));
    }

    private static void requireLog(JobId id, List<JobLogLine> lines) {
        Objects.requireNonNull(id, "id");
        if (lines.size() > JobConstraints.MAX_LOG_LINES) {
            throw new IllegalArgumentException("at most " + JobConstraints.MAX_LOG_LINES
                    + " log lines can be added at once, got " + lines.size());
        }
    }

    /** Appends to a job's log, for a {@link TableWork}, which returns something. */
    private Void append(Connection connection, JobId id, List<JobLogLine> lines) throws SQLException {
        outputs.append(connection, id, lines);
        return null;
    }

    private static void requireLimit(int limit) {
        if (limit < 1 || limit > PageRequest.MAX_LIMIT) {
            throw new IllegalArgumentException(
                    "limit must be between 1 and " + PageRequest.MAX_LIMIT + ", got " + limit);
        }
    }

    private static void requirePositive(Duration duration, String name) {
        Objects.requireNonNull(duration, name);
        if (duration.isNegative() || duration.isZero()) {
            throw new IllegalArgumentException(name + " must be positive: " + duration);
        }
    }

    private static void requirePurge(JobState state, Duration olderThan, int limit) {
        Objects.requireNonNull(state, "state");
        if (state != JobState.SUCCEEDED && state != JobState.FAILED && state != JobState.DELETED) {
            throw new IllegalArgumentException(
                    "only SUCCEEDED, FAILED and DELETED jobs can be purged, not " + state);
        }
        Objects.requireNonNull(olderThan, "olderThan");
        if (olderThan.isNegative()) {
            throw new IllegalArgumentException("olderThan must not be negative: " + olderThan);
        }
        requireLimit(limit);
    }

    // ---------------------------------------------------------------- operations shared with the view

    /** Runs a write on a connection: one from the pool, or the caller's. */
    @FunctionalInterface
    private interface Runner {
        Job run(String action, TableWork<Job> work);
    }

    @FunctionalInterface
    private interface TableWork<T> {
        T run(Connection connection) throws SQLException;
    }

    /** Borrows a connection and runs {@code work} in a transaction of its own. */
    private <T> T withConnection(String action, TableWork<T> work) {
        try (Connection connection = dataSource.getConnection()) {
            return Sql.ownTransaction(connection, () -> work.run(connection));
        } catch (SQLException e) {
            throw new JobStorageException("cannot " + action, e);
        }
    }

    private Job write(Runner runner, Job job, UnaryOperator<Job> change) {
        Objects.requireNonNull(job, "job");
        return runner.run("write job " + job.id(), connection -> table.write(connection, job, change));
    }

    private UnaryOperator<Job> renewal(Duration leaseDuration) {
        Objects.requireNonNull(leaseDuration, "leaseDuration");
        if (leaseDuration.isNegative() || leaseDuration.isZero()) {
            throw new IllegalArgumentException("leaseDuration must be positive: " + leaseDuration);
        }
        return stored -> stored.renewLease(table.clock().instant().plus(leaseDuration));
    }

    private UnaryOperator<Job> failing(JobFailure failure) {
        Objects.requireNonNull(failure, "failure");
        return stored -> stored.fail(table.clock().instant(), failure);
    }

    private UnaryOperator<Job> rescheduling(Instant scheduledAt, String reason) {
        Objects.requireNonNull(scheduledAt, "scheduledAt");
        Objects.requireNonNull(reason, "reason");
        return stored -> stored.schedule(table.clock().instant(), scheduledAt, reason);
    }

    private UnaryOperator<Job> enqueuing(String reason) {
        Objects.requireNonNull(reason, "reason");
        return stored -> stored.enqueue(table.clock().instant(), reason);
    }

    private UnaryOperator<Job> releasing(String reason) {
        Objects.requireNonNull(reason, "reason");
        return stored -> stored.release(table.clock().instant(), reason);
    }

    private UnaryOperator<Job> deleting(String reason) {
        Objects.requireNonNull(reason, "reason");
        return stored -> stored.delete(table.clock().instant(), reason);
    }

    /** The view {@link #transactional} returns: every operation runs on the caller's connection. */
    private final class ConnectionJobStorage implements JobStorage {

        private final Connection connection;

        ConnectionJobStorage(Connection connection) {
            this.connection = connection;
        }

        @Override
        public Job create(Job job) {
            Objects.requireNonNull(job, "job");
            return onConnection("create job " + job.id(), c -> table.insert(c, job));
        }

        @Override
        public List<Job> createAll(List<Job> jobs) {
            Objects.requireNonNull(jobs, "jobs");
            if (jobs.isEmpty()) {
                return List.of();
            }
            return onConnection("create " + jobs.size() + " jobs",
                    c -> Sql.atomically(c, () -> table.insertAll(c, jobs)));
        }

        @Override
        public List<Job> claim(ClaimRequest request) {
            Objects.requireNonNull(request, "request");
            return onConnection("claim jobs from queue " + request.queue(),
                    c -> Sql.inTransaction(c, () -> table.claim(c, request)));
        }

        @Override
        public Job renewLease(Job job, Duration leaseDuration) {
            return write(this::onConnection, job, renewal(leaseDuration));
        }

        @Override
        public Job complete(Job job) {
            return write(this::onConnection, job, stored -> stored.succeed(table.clock().instant()));
        }

        @Override
        public Job fail(Job job, JobFailure failure) {
            return write(this::onConnection, job, failing(failure));
        }

        @Override
        public Job reschedule(Job job, Instant scheduledAt, String reason) {
            return write(this::onConnection, job, rescheduling(scheduledAt, reason));
        }

        @Override
        public Job enqueue(Job job, String reason) {
            return write(this::onConnection, job, enqueuing(reason));
        }

        @Override
        public Job release(Job job, String reason) {
            return write(this::onConnection, job, releasing(reason));
        }

        @Override
        public Job delete(Job job, String reason) {
            return write(this::onConnection, job, deleting(reason));
        }

        @Override
        public Optional<Job> find(JobId id) {
            Objects.requireNonNull(id, "id");
            return onConnection("find job " + id, c -> table.find(c, id));
        }

        @Override
        public Page<Job> findByState(JobState state, PageRequest page) {
            Objects.requireNonNull(state, "state");
            Objects.requireNonNull(page, "page");
            return onConnection("find " + state + " jobs", c -> table.findByState(c, state, page));
        }

        @Override
        public List<Job> findExpiredLeases(int limit) {
            requireLimit(limit);
            return onConnection("find expired leases", c -> table.findExpiredLeases(c, limit));
        }

        @Override
        public int purge(JobState state, Duration olderThan, int limit) {
            requirePurge(state, olderThan, limit);
            return onConnection("purge " + state + " jobs",
                    c -> table.purge(c, state, table.clock().instant().minus(olderThan), limit));
        }

        @Override
        public void appendLog(JobId id, List<JobLogLine> lines) {
            requireLog(id, lines);
            if (!lines.isEmpty()) {
                onConnection("add to the log of job " + id, c -> Sql.inTransaction(c, () -> append(c, id, lines)));
            }
        }

        @Override
        public List<JobLogLine> findLog(JobId id, long afterSequence, int limit) {
            Objects.requireNonNull(id, "id");
            requireLimit(limit);
            return onConnection("read the log of job " + id,
                    c -> outputs.findLines(c, id, afterSequence, limit));
        }

        @Override
        public void saveProgress(JobId id, JobProgress progress) {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(progress, "progress");
            onConnection("store the progress of job " + id, c -> {
                outputs.saveProgress(c, id, progress);
                return null;
            });
        }

        @Override
        public Optional<JobProgress> findProgress(JobId id) {
            Objects.requireNonNull(id, "id");
            return onConnection("read the progress of job " + id, c -> outputs.findProgress(c, id));
        }

        @Override
        public ServerStatus heartbeat(ServerInfo server) {
            Objects.requireNonNull(server, "server");
            return onConnection("record the heartbeat of server " + server.id(), c -> servers.heartbeat(c, server));
        }

        @Override
        public List<ServerStatus> findServers() {
            return onConnection("find servers", servers::findAll);
        }

        @Override
        public boolean removeServer(String serverId) {
            Objects.requireNonNull(serverId, "serverId");
            return onConnection("remove server " + serverId, c -> servers.remove(c, serverId));
        }

        @Override
        public int removeServersSilentFor(Duration timeout) {
            requirePositive(timeout, "timeout");
            return onConnection("remove silent servers", c -> servers.removeSilentFor(c, timeout));
        }

        @Override
        public boolean acquireMaster(String serverId, Duration leaseDuration) {
            Objects.requireNonNull(serverId, "serverId");
            requirePositive(leaseDuration, "leaseDuration");
            return onConnection("acquire the master lease for " + serverId,
                    c -> servers.acquireMaster(c, serverId, leaseDuration));
        }

        @Override
        public void releaseMaster(String serverId) {
            Objects.requireNonNull(serverId, "serverId");
            onConnection("release the master lease of " + serverId, c -> {
                servers.releaseMaster(c, serverId);
                return null;
            });
        }

        private <T> T onConnection(String action, TableWork<T> work) {
            try {
                return work.run(connection);
            } catch (SQLException e) {
                throw new JobStorageException("cannot " + action, e);
            }
        }
    }

    /** Configures a {@link PostgresJobStorage}. */
    public static final class Builder {

        private final DataSource dataSource;
        private String schema = "public";
        private Clock clock = Clock.systemUTC();
        private JsonMapper jsonMapper;
        private boolean applyMigrations = true;

        private Builder(DataSource dataSource) {
            this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        }

        /**
         * Sets the schema that holds Milau's tables. It is created on startup if it does not exist
         * and migrations are applied. Default {@code public}.
         *
         * @param schema a lowercase identifier: letters, digits and underscores, at most 63
         * @return this builder
         * @throws IllegalArgumentException if the name is not such an identifier
         */
        public Builder schema(String schema) {
            Sql.quoteSchema(schema);
            this.schema = schema;
            return this;
        }

        /**
         * Sets the clock that stamps every state change and judges due times and lease expiry.
         * Default the system UTC clock.
         *
         * @param clock the clock
         * @return this builder
         */
        public Builder clock(Clock clock) {
            this.clock = Objects.requireNonNull(clock, "clock");
            return this;
        }

        /**
         * Sets the JSON mapper that writes and reads the stored state history and metadata. Default
         * {@link JacksonJsonMapper}.
         *
         * @param jsonMapper the mapper
         * @return this builder
         */
        public Builder jsonMapper(JsonMapper jsonMapper) {
            this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
            return this;
        }

        /**
         * Sets whether {@link #build()} applies pending migrations. With {@code true}, the default,
         * the schema is brought up to date on startup; several nodes starting at once are safe. With
         * {@code false}, for deployments that apply the SQL files themselves, {@link #build()} only
         * checks that every migration is applied and fails if one is missing.
         *
         * @param applyMigrations whether to apply pending migrations on startup
         * @return this builder
         */
        public Builder applyMigrations(boolean applyMigrations) {
            this.applyMigrations = applyMigrations;
            return this;
        }

        /**
         * Brings the schema up to date, or checks it is, and creates the provider.
         *
         * @return the provider
         * @throws JobStorageException if the schema cannot be migrated, or is not up to date when
         *     migrations are not applied
         */
        public PostgresJobStorage build() {
            try (Connection connection = dataSource.getConnection()) {
                if (applyMigrations) {
                    SchemaMigrations.migrate(connection, schema);
                } else {
                    SchemaMigrations.verify(connection, schema);
                }
            } catch (SQLException e) {
                throw new JobStorageException("cannot connect to PostgreSQL to prepare schema " + schema, e);
            }
            return new PostgresJobStorage(
                    dataSource, schema, clock, jsonMapper == null ? new JacksonJsonMapper() : jsonMapper);
        }
    }
}
