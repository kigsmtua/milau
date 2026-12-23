package io.github.kigsmtua.milau.storage.postgres;

import io.github.kigsmtua.milau.core.job.JobConstraints;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobLogLevel;
import io.github.kigsmtua.milau.core.job.JobLogLine;
import io.github.kigsmtua.milau.core.job.JobProgress;
import io.github.kigsmtua.milau.core.storage.JobNotFoundException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The SQL behind the logs and progress of {@link PostgresJobStorage}: the {@code milau_job_output} and
 * {@code milau_job_logs} tables. Callers decide the transaction; {@link #append} must run inside one.
 */
final class JobOutputTable {

    /** The SQLSTATE of a write that refers to a row that is gone: the job was purged meanwhile. */
    private static final String FOREIGN_KEY_VIOLATION = "23503";

    private final String jobExists;
    private final String reserveSequences;
    private final String insertLine;
    private final String deleteOldLines;
    private final String selectLines;
    private final String upsertProgress;
    private final String selectProgress;

    JobOutputTable(String quotedSchema) {
        String jobs = quotedSchema + ".milau_jobs";
        String output = quotedSchema + ".milau_job_output";
        String logs = quotedSchema + ".milau_job_logs";
        jobExists = "select 1 from " + jobs + " where id = ?";
        // Inserts nothing, and so returns nothing, when there is no such job.
        reserveSequences = "insert into " + output + " as o (job_id, last_log_sequence) select id, ? from " + jobs
                + " where id = ? on conflict (job_id) do update"
                + " set last_log_sequence = o.last_log_sequence + excluded.last_log_sequence"
                + " returning last_log_sequence";
        insertLine = "insert into " + logs + " (job_id, sequence, attempt, logged_at, level, message)"
                + " values (?, ?, ?, ?, ?, ?)";
        deleteOldLines = "delete from " + logs + " where job_id = ? and sequence <= ?";
        selectLines = "select sequence, attempt, logged_at, level, message from " + logs
                + " where job_id = ? and sequence > ? order by sequence limit ?";
        upsertProgress = "insert into " + output
                + " as o (job_id, progress_attempt, progress_done, progress_total, progress_at)"
                + " select id, ?, ?, ?, ? from " + jobs + " where id = ? on conflict (job_id) do update"
                + " set progress_attempt = excluded.progress_attempt, progress_done = excluded.progress_done,"
                + " progress_total = excluded.progress_total, progress_at = excluded.progress_at"
                + " where o.progress_attempt is null or o.progress_attempt <= excluded.progress_attempt";
        selectProgress = "select progress_attempt, progress_done, progress_total, progress_at from " + output
                + " where job_id = ? and progress_attempt is not null";
    }

    /**
     * Adds lines to a job's log and deletes the lines that no longer fit. Runs inside a transaction:
     * the job's output row stays locked until it ends, so the lines of concurrent calls get
     * consecutive numbers and become visible in order.
     */
    void append(Connection connection, JobId id, List<JobLogLine> lines) throws SQLException {
        try {
            long last = reserveSequences(connection, id, lines.size());
            long sequence = last - lines.size();
            try (PreparedStatement statement = connection.prepareStatement(insertLine)) {
                for (JobLogLine line : lines) {
                    statement.setObject(1, id.value());
                    statement.setLong(2, ++sequence);
                    statement.setInt(3, line.attempt());
                    statement.setObject(4, Sql.timestamp(line.at()));
                    statement.setString(5, line.level().name());
                    statement.setString(6, line.message());
                    statement.addBatch();
                }
                statement.executeBatch();
            }
            if (last > JobConstraints.MAX_LOG_LINES) {
                try (PreparedStatement statement = connection.prepareStatement(deleteOldLines)) {
                    statement.setObject(1, id.value());
                    statement.setLong(2, last - JobConstraints.MAX_LOG_LINES);
                    statement.executeUpdate();
                }
            }
        } catch (SQLException e) {
            if (FOREIGN_KEY_VIOLATION.equals(e.getSQLState())) {
                throw new JobNotFoundException(id);
            }
            throw e;
        }
    }

    /** Moves the job's last line number on by {@code count} and returns it, keeping the row locked. */
    private long reserveSequences(Connection connection, JobId id, int count) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(reserveSequences)) {
            statement.setLong(1, count);
            statement.setObject(2, id.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    throw new JobNotFoundException(id);
                }
                return rows.getLong(1);
            }
        }
    }

    List<JobLogLine> findLines(Connection connection, JobId id, long afterSequence, int limit) throws SQLException {
        var lines = new ArrayList<JobLogLine>();
        try (PreparedStatement statement = connection.prepareStatement(selectLines)) {
            statement.setObject(1, id.value());
            statement.setLong(2, afterSequence);
            statement.setInt(3, limit);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    lines.add(new JobLogLine(rows.getLong(1), rows.getInt(2),
                            Sql.instant(rows.getObject(3, OffsetDateTime.class)),
                            JobLogLevel.valueOf(rows.getString(4)), rows.getString(5)));
                }
            }
        }
        return List.copyOf(lines);
    }

    void saveProgress(Connection connection, JobId id, JobProgress progress) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(upsertProgress)) {
            statement.setInt(1, progress.attempt());
            statement.setLong(2, progress.done());
            statement.setLong(3, progress.total());
            statement.setObject(4, Sql.timestamp(progress.at()));
            statement.setObject(5, id.value());
            // Nothing is written for a missing job, and for progress a later attempt has replaced.
            if (statement.executeUpdate() == 0 && !exists(connection, id)) {
                throw new JobNotFoundException(id);
            }
        } catch (SQLException e) {
            if (FOREIGN_KEY_VIOLATION.equals(e.getSQLState())) {
                throw new JobNotFoundException(id);
            }
            throw e;
        }
    }

    Optional<JobProgress> findProgress(Connection connection, JobId id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(selectProgress)) {
            statement.setObject(1, id.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next()
                        ? Optional.of(new JobProgress(rows.getInt(1), rows.getLong(2), rows.getLong(3),
                                Sql.instant(rows.getObject(4, OffsetDateTime.class))))
                        : Optional.empty();
            }
        }
    }

    private boolean exists(Connection connection, JobId id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(jobExists)) {
            statement.setObject(1, id.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }
}
