package io.github.kigsmtua.milau.storage.postgres;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.json.JobRecordJson;
import io.github.kigsmtua.milau.core.recurring.MissedRunPolicy;
import io.github.kigsmtua.milau.core.recurring.RecurringJob;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import io.github.kigsmtua.milau.core.storage.JobStorageException;
import io.github.kigsmtua.milau.core.storage.Page;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.core.storage.RecurringJobNotFoundException;
import io.github.kigsmtua.milau.core.storage.RecurringJobVersionConflictException;
import io.github.kigsmtua.milau.core.storage.RecurringRun;
import io.github.kigsmtua.milau.core.storage.ScheduledRuns;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The SQL behind recurring jobs: the {@code milau_recurring_jobs} table and the
 * {@code milau_recurring_runs} table that keeps one run per slot. Callers decide the transaction;
 * {@link #save} and {@link #scheduleRuns} must run inside one.
 */
final class RecurringJobTable {

    private static final Logger LOG = LoggerFactory.getLogger(RecurringJobTable.class);

    private static final String COLUMNS = "id, schedule, zone, type, queue, name, args, labels, metadata, "
            + "max_retries, missed_run_policy, next_run_at, created_at, updated_at, version";

    /** How many columns {@link #COLUMNS} lists. */
    private static final int COLUMN_COUNT = 15;

    private final Clock clock;
    private final JobRecordJson json;
    private final JobTable jobs;
    private final String insert;
    private final String update;
    private final String selectById;
    private final String lockById;
    private final String selectPage;
    private final String count;
    private final String selectDue;
    private final String selectDueAfter;
    private final String delete;
    private final String insertRun;
    private final String moveNextRun;

    RecurringJobTable(String quotedSchema, Clock clock, JobRecordJson json, JobTable jobs) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.json = Objects.requireNonNull(json, "json");
        this.jobs = Objects.requireNonNull(jobs, "jobs");
        String table = quotedSchema + ".milau_recurring_jobs";
        String runs = quotedSchema + ".milau_recurring_runs";
        insert = "insert into " + table + " (" + COLUMNS + ") "
                + "values (?, ?, ?, ?, ?, ?, ?, ?, ?::json, ?, ?, ?, ?, ?, ?) on conflict (id) do nothing";
        update = "update " + table + " set schedule = ?, zone = ?, type = ?, queue = ?, name = ?, args = ?, "
                + "labels = ?, metadata = ?::json, max_retries = ?, missed_run_policy = ?, next_run_at = ?, "
                + "created_at = ?, updated_at = ?, version = ? where id = ? and version = ?";
        selectById = "select " + COLUMNS + " from " + table + " where id = ?";
        lockById = selectById + " for update";
        selectPage = "select " + COLUMNS + ", count(*) over () from " + table + " order by id limit ? offset ?";
        count = "select count(*) from " + table;
        selectDue = "select " + COLUMNS + " from " + table
                + " where next_run_at <= ? order by next_run_at, id limit ?";
        selectDueAfter = "select " + COLUMNS + " from " + table
                + " where next_run_at <= ? and (next_run_at, id) > (?, ?) order by next_run_at, id limit ?";
        delete = "delete from " + table + " where id = ?";
        // A slot that already has a run inserts nothing, without an error that would abort the
        // transaction; a concurrent insert of the same slot makes this one wait for its outcome.
        insertRun = "insert into " + runs + " (recurring_job_id, slot, job_id) values (?, ?, ?) "
                + "on conflict (recurring_job_id, slot) do nothing";
        moveNextRun = "update " + table + " set next_run_at = ?, version = ? where id = ? and version = ?";
    }

    /**
     * Creates or updates a recurring job. Runs inside a transaction: the row is locked while the
     * update is worked out, so concurrent saves of one id apply one after the other.
     */
    RecurringJob save(Connection connection, RecurringJobDefinition definition) throws SQLException {
        Objects.requireNonNull(definition, "definition");
        Instant now = clock.instant();
        // Two rounds: an insert that loses to a concurrent insert of the same id finds the row the
        // second time.
        for (int round = 0; round < 2; round++) {
            Optional<RecurringJob> stored = find(connection, lockById, definition.id());
            if (stored.isPresent()) {
                RecurringJob current = stored.get();
                RecurringJob updated = current.update(definition, now);
                if (updated == current) {
                    return current;
                }
                RecurringJob next = updated.withVersion(current.version() + 1);
                write(connection, next, current.version());
                return next;
            }
            RecurringJob created = RecurringJob.create(definition, now).withVersion(1);
            if (insert(connection, created)) {
                return created;
            }
        }
        throw new JobStorageException("recurring job " + definition.id()
                + " was created and deleted while it was being saved; save it again");
    }

    Optional<RecurringJob> find(Connection connection, String id) throws SQLException {
        return find(connection, selectById, Objects.requireNonNull(id, "id"));
    }

    Page<RecurringJob> findPage(Connection connection, PageRequest page) throws SQLException {
        var items = new ArrayList<RecurringJob>();
        long total = 0;
        try (PreparedStatement statement = connection.prepareStatement(selectPage)) {
            statement.setInt(1, page.limit());
            statement.setInt(2, page.offset());
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    items.add(read(rows));
                    total = rows.getLong(COLUMN_COUNT + 1);
                }
            }
        }
        if (items.isEmpty() && page.offset() > 0) {
            try (PreparedStatement statement = connection.prepareStatement(count);
                    ResultSet rows = statement.executeQuery()) {
                rows.next();
                total = rows.getLong(1);
            }
        }
        return new Page<>(items, total, page);
    }

    /**
     * Reads up to {@code limit} due recurring jobs. A row that cannot be read is logged and skipped,
     * and the read carries on past it, so fewer than {@code limit} jobs means no more are due.
     */
    List<RecurringJob> findDue(Connection connection, Instant dueBy, int limit) throws SQLException {
        var due = new ArrayList<RecurringJob>();
        OffsetDateTime afterNextRunAt = null;
        String afterId = null;
        while (due.size() < limit) {
            int wanted = limit - due.size();
            int fetched = 0;
            try (PreparedStatement statement = connection.prepareStatement(
                    afterId == null ? selectDue : selectDueAfter)) {
                int parameter = 1;
                statement.setObject(parameter++, Sql.timestamp(dueBy.truncatedTo(ChronoUnit.MICROS)));
                if (afterId != null) {
                    statement.setObject(parameter++, afterNextRunAt);
                    statement.setString(parameter++, afterId);
                }
                statement.setInt(parameter, wanted);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        fetched++;
                        afterId = rows.getString(1);
                        afterNextRunAt = rows.getObject(12, OffsetDateTime.class);
                        try {
                            due.add(read(rows));
                        } catch (JobStorageException e) {
                            LOG.warn("Skipping due recurring job {}: it cannot be read", afterId, e);
                        }
                    }
                }
            }
            if (fetched < wanted) {
                break;
            }
        }
        return List.copyOf(due);
    }

    /**
     * Creates the runs whose slots have none yet and moves the next run on. Runs inside a
     * transaction: the recurring job's row is locked first, so a concurrent scheduler waits and then
     * fails the version check, and the run rows' primary key keeps one run per slot in any case.
     */
    ScheduledRuns scheduleRuns(Connection connection, RecurringJob recurringJob, List<RecurringRun> runs,
            Instant nextRunAt) throws SQLException {
        Objects.requireNonNull(recurringJob, "recurringJob");
        Objects.requireNonNull(nextRunAt, "nextRunAt");
        var slots = new HashSet<Instant>();
        for (RecurringRun run : Objects.requireNonNull(runs, "runs")) {
            if (!slots.add(run.slot())) {
                throw new IllegalArgumentException("two runs of recurring job " + recurringJob.id()
                        + " are for slot " + run.slot());
            }
        }
        RecurringJob stored = find(connection, lockById, recurringJob.id())
                .orElseThrow(() -> new RecurringJobNotFoundException(recurringJob.id()));
        if (stored.version() != recurringJob.version()) {
            throw new RecurringJobVersionConflictException(recurringJob.id(), recurringJob.version(), stored.version());
        }
        var created = new ArrayList<Job>(runs.size());
        try (PreparedStatement statement = connection.prepareStatement(insertRun)) {
            for (RecurringRun run : runs) {
                statement.setString(1, stored.id());
                statement.setObject(2, Sql.timestamp(run.slot().truncatedTo(ChronoUnit.MICROS)));
                statement.setObject(3, run.job().id().value());
                // The job_id foreign key is deferred, so the slot is claimed before the job exists.
                if (statement.executeUpdate() == 1) {
                    created.add(jobs.insert(connection, run.job()));
                }
            }
        }
        RecurringJob next = stored.withNextRunAt(nextRunAt).withVersion(stored.version() + 1);
        try (PreparedStatement statement = connection.prepareStatement(moveNextRun)) {
            statement.setObject(1, Sql.timestamp(next.nextRunAt()));
            statement.setLong(2, next.version());
            statement.setString(3, next.id());
            statement.setLong(4, stored.version());
            if (statement.executeUpdate() != 1) {
                // The row is locked by this transaction, so this cannot happen; refuse to go on.
                throw new JobStorageException("recurring job " + next.id() + " changed while locked");
            }
        }
        return new ScheduledRuns(next, created);
    }

    boolean delete(Connection connection, String id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(delete)) {
            statement.setString(1, Objects.requireNonNull(id, "id"));
            return statement.executeUpdate() > 0;
        }
    }

    private Optional<RecurringJob> find(Connection connection, String sql, String id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, id);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(read(rows)) : Optional.empty();
            }
        }
    }

    private boolean insert(Connection connection, RecurringJob recurringJob) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(insert)) {
            Array labels = connection.createArrayOf("text", recurringJob.definition().labels().toArray());
            try {
                statement.setString(1, recurringJob.id());
                int next = setDefinition(statement, 2, recurringJob, labels);
                statement.setLong(next, recurringJob.version());
                return statement.executeUpdate() == 1;
            } finally {
                labels.free();
            }
        }
    }

    private void write(Connection connection, RecurringJob recurringJob, long expectedVersion) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(update)) {
            Array labels = connection.createArrayOf("text", recurringJob.definition().labels().toArray());
            try {
                int next = setDefinition(statement, 1, recurringJob, labels);
                statement.setLong(next, recurringJob.version());
                statement.setString(next + 1, recurringJob.id());
                statement.setLong(next + 2, expectedVersion);
                if (statement.executeUpdate() != 1) {
                    throw new JobStorageException("recurring job " + recurringJob.id() + " changed while locked");
                }
            } finally {
                labels.free();
            }
        }
    }

    /**
     * Sets schedule through updated_at from {@code first} on, and returns the next parameter index.
     */
    private int setDefinition(PreparedStatement statement, int first, RecurringJob recurringJob, Array labels)
            throws SQLException {
        RecurringJobDefinition definition = recurringJob.definition();
        ZoneId zone = definition.schedule().zone();
        statement.setString(first, definition.schedule().expression());
        statement.setString(first + 1, zone == null ? null : zone.getId());
        statement.setString(first + 2, definition.type());
        statement.setString(first + 3, definition.queue());
        statement.setString(first + 4, definition.name());
        statement.setString(first + 5, definition.args());
        statement.setArray(first + 6, labels);
        statement.setString(first + 7, json.writeMetadata(definition.metadata()));
        statement.setInt(first + 8, definition.maxRetries());
        statement.setString(first + 9, definition.missedRunPolicy().name());
        statement.setObject(first + 10, Sql.timestamp(recurringJob.nextRunAt()));
        statement.setObject(first + 11, Sql.timestamp(recurringJob.createdAt()));
        statement.setObject(first + 12, Sql.timestamp(recurringJob.updatedAt()));
        return first + 13;
    }

    /** Rebuilds a recurring job from the {@link #COLUMNS} of the current row. */
    private RecurringJob read(ResultSet row) throws SQLException {
        String id = row.getString(1);
        try {
            String zone = row.getString(3);
            Array labelArray = row.getArray(8);
            List<String> labels;
            try {
                labels = List.of((String[]) labelArray.getArray());
            } finally {
                labelArray.free();
            }
            var definition = new RecurringJobDefinition(
                    id,
                    Schedule.parse(row.getString(2), zone == null ? null : ZoneId.of(zone)),
                    row.getString(4),
                    row.getString(5),
                    row.getString(6),
                    row.getString(7),
                    labels,
                    json.readMetadata(row.getString(9)),
                    row.getInt(10),
                    MissedRunPolicy.valueOf(row.getString(11)));
            return new RecurringJob(
                    definition,
                    Sql.instant(row.getObject(12, OffsetDateTime.class)),
                    Sql.instant(row.getObject(13, OffsetDateTime.class)),
                    Sql.instant(row.getObject(14, OffsetDateTime.class)),
                    row.getLong(15));
        } catch (RuntimeException e) {
            throw new JobStorageException("recurring job " + id + " is stored in a form this version of Milau "
                    + "cannot read", e);
        }
    }
}
