package io.github.kigsmtua.milau.storage.postgres;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobDescriptor;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.job.Lease;
import io.github.kigsmtua.milau.core.storage.ClaimRequest;
import io.github.kigsmtua.milau.core.storage.JobAlreadyExistsException;
import io.github.kigsmtua.milau.core.storage.JobNotFoundException;
import io.github.kigsmtua.milau.core.storage.JobStorageException;
import io.github.kigsmtua.milau.core.storage.JobVersionConflictException;
import io.github.kigsmtua.milau.core.storage.Page;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.UnaryOperator;

/**
 * The SQL behind {@link PostgresJobStorage}: every operation on the {@code milau_jobs} table, given a
 * connection. Callers decide the transaction; {@link #claim} must run inside one.
 *
 * <p>A row holds the job's descriptor, version, attempt, lease and history, which together rebuild
 * the {@link Job}. It also holds {@code state}, {@code ready_at} and {@code updated_at}, derived from
 * the job, which the indexes and queries use.
 */
final class JobTable {

    /** The columns a {@link Job} is read from, in the order {@link #read} expects. */
    private static final String JOB_COLUMNS = "id, type, queue, name, args, labels, metadata, "
            + "max_retries, created_at, version, attempt, lease_owner, lease_expires_at, history";

    /** How many columns {@link #JOB_COLUMNS} lists. */
    private static final int JOB_COLUMN_COUNT = 14;

    private final Clock clock;
    private final JobJson json;
    private final String insert;
    private final String update;
    private final String selectById;
    private final String selectVersion;
    private final String selectClaimable;
    private final String selectByState;
    private final String countByState;
    private final String selectExpiredLeases;
    private final String table;

    JobTable(String quotedSchema, Clock clock, JobJson json) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.json = Objects.requireNonNull(json, "json");
        String table = quotedSchema + ".milau_jobs";
        this.table = table;
        insert = "insert into " + table + " (id, type, queue, name, args, labels, metadata, max_retries, "
                + "created_at, state, version, attempt, ready_at, lease_owner, lease_expires_at, "
                + "updated_at, history) "
                + "values (?, ?, ?, ?, ?, ?, ?::json, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::json) "
                // A taken id inserts nothing rather than raising an error, which would abort the
                // caller's transaction when the job is created in one.
                + "on conflict (id) do nothing";
        update = "update " + table + " set state = ?, version = ?, attempt = ?, ready_at = ?, "
                + "lease_owner = ?, lease_expires_at = ?, updated_at = ?, history = ?::json "
                + "where id = ? and version = ?";
        selectById = "select " + JOB_COLUMNS + " from " + table + " where id = ?";
        selectVersion = "select version from " + table + " where id = ?";
        // Row locks taken here are held until the claim commits; rows another claim has locked are
        // skipped rather than waited for, so concurrent claimers never block each other or take the
        // same job.
        selectClaimable = "select " + JOB_COLUMNS + " from " + table
                + " where queue = ? and ready_at <= ? order by ready_at, id limit ? for update skip locked";
        selectByState = "select " + JOB_COLUMNS + ", count(*) over () from " + table
                + " where state = ? order by id limit ? offset ?";
        countByState = "select count(*) from " + table + " where state = ?";
        selectExpiredLeases = "select " + JOB_COLUMNS + " from " + table
                + " where lease_expires_at <= ? order by lease_expires_at, id limit ?";
    }

    Clock clock() {
        return clock;
    }

    Job insert(Connection connection, Job job) throws SQLException {
        Objects.requireNonNull(job, "job");
        if (job.version() != 0 || job.history().size() != 1) {
            throw new IllegalArgumentException("job " + job.id() + " is not new: version " + job.version()
                    + ", " + job.history().size() + " state changes");
        }
        Job stored = job.withVersion(1);
        JobDescriptor descriptor = stored.descriptor();
        try (PreparedStatement statement = connection.prepareStatement(insert)) {
            Array labels = connection.createArrayOf("text", descriptor.labels().toArray());
            try {
                statement.setObject(1, descriptor.id().value());
                statement.setString(2, descriptor.type());
                statement.setString(3, descriptor.queue());
                statement.setString(4, descriptor.name());
                statement.setString(5, descriptor.args());
                statement.setArray(6, labels);
                statement.setString(7, json.writeMetadata(descriptor.metadata()));
                statement.setInt(8, descriptor.maxRetries());
                statement.setObject(9, Sql.timestamp(descriptor.createdAt()));
                setBookkeeping(statement, 10, stored);
                if (statement.executeUpdate() == 0) {
                    throw new JobAlreadyExistsException(job.id());
                }
            } finally {
                labels.free();
            }
        }
        return stored;
    }

    /**
     * Claims jobs. Runs inside a transaction: the claimed rows stay locked until it ends, so the
     * select and the updates are one atomic step.
     */
    List<Job> claim(Connection connection, ClaimRequest request) throws SQLException {
        Objects.requireNonNull(request, "request");
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var claimed = new ArrayList<Job>(request.limit());
        try (PreparedStatement select = connection.prepareStatement(selectClaimable)) {
            select.setString(1, request.queue());
            select.setObject(2, Sql.timestamp(now));
            select.setInt(3, request.limit());
            try (ResultSet rows = select.executeQuery()) {
                while (rows.next()) {
                    Job candidate = read(rows);
                    claimed.add(candidate
                            .claim(now, request.owner(), request.leaseDuration())
                            .withVersion(candidate.version() + 1));
                }
            }
        }
        if (claimed.isEmpty()) {
            return List.of();
        }
        try (PreparedStatement statement = connection.prepareStatement(update)) {
            for (Job job : claimed) {
                setUpdate(statement, job, job.version() - 1);
                statement.addBatch();
            }
            int[] counts = statement.executeBatch();
            for (int i = 0; i < counts.length; i++) {
                if (counts[i] != 1 && counts[i] != PreparedStatement.SUCCESS_NO_INFO) {
                    // The rows are locked by this transaction, so this cannot happen; refuse to go on.
                    throw new JobStorageException("claimed job " + claimed.get(i).id()
                            + " changed while locked; the claim is rolled back");
                }
            }
        }
        return List.copyOf(claimed);
    }

    /**
     * Applies {@code change} to the stored job if it is still at the version of {@code job}, and
     * stores the result at the next version. The update repeats the version check, so a writer that
     * raced this one between the read and the update is detected rather than overwritten.
     */
    Job write(Connection connection, Job job, UnaryOperator<Job> change) throws SQLException {
        Objects.requireNonNull(job, "job");
        Job stored = find(connection, job.id()).orElseThrow(() -> new JobNotFoundException(job.id()));
        if (stored.version() != job.version()) {
            throw new JobVersionConflictException(job.id(), job.version(), stored.version());
        }
        Job next = change.apply(stored).withVersion(stored.version() + 1);
        try (PreparedStatement statement = connection.prepareStatement(update)) {
            setUpdate(statement, next, stored.version());
            if (statement.executeUpdate() == 1) {
                return next;
            }
        }
        OptionalLong actual = version(connection, job.id());
        if (actual.isEmpty()) {
            throw new JobNotFoundException(job.id());
        }
        throw new JobVersionConflictException(job.id(), job.version(), actual.getAsLong());
    }

    Optional<Job> find(Connection connection, JobId id) throws SQLException {
        Objects.requireNonNull(id, "id");
        try (PreparedStatement statement = connection.prepareStatement(selectById)) {
            statement.setObject(1, id.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(read(rows)) : Optional.empty();
            }
        }
    }

    Page<Job> findByState(Connection connection, JobState state, PageRequest page) throws SQLException {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(page, "page");
        var items = new ArrayList<Job>();
        long total = 0;
        try (PreparedStatement statement = connection.prepareStatement(selectByState)) {
            statement.setString(1, state.name());
            statement.setInt(2, page.limit());
            statement.setInt(3, page.offset());
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    items.add(read(rows));
                    // The window count comes from the same snapshot as the page, so the two agree.
                    total = rows.getLong(JOB_COLUMN_COUNT + 1);
                }
            }
        }
        if (items.isEmpty() && page.offset() > 0) {
            try (PreparedStatement statement = connection.prepareStatement(countByState)) {
                statement.setString(1, state.name());
                try (ResultSet rows = statement.executeQuery()) {
                    rows.next();
                    total = rows.getLong(1);
                }
            }
        }
        return new Page<>(items, total, page);
    }

    List<Job> findExpiredLeases(Connection connection, int limit) throws SQLException {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var jobs = new ArrayList<Job>();
        try (PreparedStatement statement = connection.prepareStatement(selectExpiredLeases)) {
            statement.setObject(1, Sql.timestamp(now));
            statement.setInt(2, limit);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    jobs.add(read(rows));
                }
            }
        }
        return List.copyOf(jobs);
    }

    /**
     * Deletes up to {@code limit} jobs in {@code state} that entered it at or before {@code cutoff}.
     * Rows another transaction has locked, such as a writer's, are skipped rather than waited for.
     */
    int purge(Connection connection, JobState state, Instant cutoff, int limit) throws SQLException {
        // The state is an enum name, written into the SQL so the planner can match the partial index.
        String purge = "delete from " + table + " where id in (select id from " + table
                + " where state = '" + state.name() + "' and updated_at <= ? order by updated_at limit ?"
                + " for update skip locked)";
        try (PreparedStatement statement = connection.prepareStatement(purge)) {
            statement.setObject(1, Sql.timestamp(cutoff.truncatedTo(ChronoUnit.MICROS)));
            statement.setInt(2, limit);
            return statement.executeUpdate();
        }
    }

    private OptionalLong version(Connection connection, JobId id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(selectVersion)) {
            statement.setObject(1, id.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? OptionalLong.of(rows.getLong(1)) : OptionalLong.empty();
            }
        }
    }

    /** Sets the update's parameters: the job's new bookkeeping, then its id and the expected version. */
    private void setUpdate(PreparedStatement statement, Job next, long expectedVersion) throws SQLException {
        int index = setBookkeeping(statement, 1, next);
        statement.setObject(index, next.id().value());
        statement.setLong(index + 1, expectedVersion);
    }

    /**
     * Sets state, version, attempt, ready_at, lease_owner, lease_expires_at, updated_at and history
     * from {@code first} on, and returns the next parameter index.
     */
    private int setBookkeeping(PreparedStatement statement, int first, Job job) throws SQLException {
        Lease lease = job.lease();
        statement.setString(first, job.state().name());
        statement.setLong(first + 1, job.version());
        statement.setInt(first + 2, job.attempt());
        statement.setObject(first + 3, Sql.timestamp(job.readyAt().orElse(null)));
        statement.setString(first + 4, lease == null ? null : lease.owner());
        statement.setObject(first + 5, Sql.timestamp(lease == null ? null : lease.expiresAt()));
        statement.setObject(first + 6, Sql.timestamp(job.updatedAt()));
        statement.setString(first + 7, json.writeHistory(job.history()));
        return first + 8;
    }

    /** Rebuilds a job from the {@link #JOB_COLUMNS} of the current row. */
    private Job read(ResultSet row) throws SQLException {
        UUID id = row.getObject(1, UUID.class);
        try {
            Array labelArray = row.getArray(6);
            List<String> labels;
            try {
                labels = List.of((String[]) labelArray.getArray());
            } finally {
                labelArray.free();
            }
            var descriptor = new JobDescriptor(
                    new JobId(id),
                    row.getString(2),
                    row.getString(3),
                    row.getString(4),
                    row.getString(5),
                    labels,
                    json.readMetadata(row.getString(7)),
                    row.getInt(8),
                    Sql.instant(row.getObject(9, OffsetDateTime.class)));
            String leaseOwner = row.getString(12);
            Lease lease = leaseOwner == null
                    ? null
                    : new Lease(leaseOwner, Sql.instant(row.getObject(13, OffsetDateTime.class)));
            return new Job(
                    descriptor, row.getLong(10), row.getInt(11), json.readHistory(row.getString(14)), lease);
        } catch (RuntimeException e) {
            throw new JobStorageException("job " + id + " is stored in a form this version of Milau "
                    + "cannot read", e);
        }
    }
}
