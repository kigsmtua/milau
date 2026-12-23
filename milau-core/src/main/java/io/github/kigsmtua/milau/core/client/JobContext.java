package io.github.kigsmtua.milau.core.client;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobId;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;

/**
 * What a running job can know about itself, and where it writes its log and progress.
 *
 * <p>The handler receives its context as an argument. Code the handler calls can read the same
 * context with {@link #current()}, without it being passed down: while a background job server runs
 * a job, the context is bound to the worker thread in a {@link ScopedValue}. A lambda job's method can
 * also take the context as a parameter: pass {@code null} for it when creating the job, and the server
 * supplies the context when the job runs.
 *
 * <pre>{@code
 * public void handle(ImportCustomers request, JobContext context) {
 *     List<Row> rows = read(request.file());
 *     context.logger().info("Importing {} rows from {}", rows.size(), request.file());
 *     for (int i = 0; i < rows.size(); i++) {
 *         save(rows.get(i));
 *         context.progress(i + 1, rows.size());
 *     }
 * }
 * }</pre>
 *
 * <p>The log and the progress are stored with the job a moment after they are written, and the
 * dashboard shows them while the job runs. Writing them does not wait for storage and never fails the
 * job. The context can be used from any thread, but {@link #current()} finds it only on the thread
 * that runs the job: give another thread the context itself, or run its code with {@link #call}.
 *
 * @param jobId the job's id
 * @param type the job type
 * @param name the job's name
 * @param attempt the current attempt, counting from 1
 * @param maxRetries how many times a failed job may be retried
 * @param labels the job's labels
 * @param metadata the job's metadata
 * @param output where the job's log lines and progress go
 */
public record JobContext(
        JobId jobId,
        String type,
        String name,
        int attempt,
        int maxRetries,
        List<String> labels,
        Map<String, String> metadata,
        JobOutput output) {

    private static final ScopedValue<JobContext> CURRENT = ScopedValue.newInstance();

    /** Requires every field and makes defensive copies. */
    public JobContext {
        Objects.requireNonNull(jobId, "jobId");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(name, "name");
        labels = List.copyOf(labels);
        metadata = Map.copyOf(metadata);
        Objects.requireNonNull(output, "output");
    }

    /**
     * Describes a job. Its log lines and progress are discarded; see {@link #withOutput}.
     *
     * @param job the job being run
     * @return its context
     */
    public static JobContext of(Job job) {
        return new JobContext(
                job.id(), job.type(), job.name(), job.attempt(), job.maxRetries(), job.labels(),
                job.metadata(), JobOutput.none());
    }

    /**
     * Returns this context with another output.
     *
     * @param newOutput where the job's log lines and progress go
     * @return the context
     */
    public JobContext withOutput(JobOutput newOutput) {
        return new JobContext(jobId, type, name, attempt, maxRetries, labels, metadata, newOutput);
    }

    /**
     * Returns an SLF4J logger that writes to this job's log, which the dashboard shows on the job's
     * page. It does not write to the application's log; {@link JobLoggers#tee} makes a logger that
     * writes to both. Every level but TRACE is on.
     *
     * <p>A job keeps its latest {@value io.github.kigsmtua.milau.core.job.JobConstraints#MAX_LOG_LINES}
     * lines, and a message is cut at
     * {@value io.github.kigsmtua.milau.core.job.JobConstraints#MAX_LOG_MESSAGE_LENGTH} characters.
     *
     * @return the job's logger, named after the job type
     */
    public Logger logger() {
        return new OutputLogger(type, output);
    }

    /**
     * Reports how far the job has got, replacing what it reported before.
     *
     * @param done how much is done, such as rows read; more than {@code total} counts as {@code total}
     * @param total how much there is to do
     * @throws IllegalArgumentException if either is negative
     */
    public void progress(long done, long total) {
        if (done < 0 || total < 0) {
            throw new IllegalArgumentException("progress must not be negative, got " + done + " of " + total);
        }
        output.progress(Math.min(done, total), total);
    }

    /**
     * Reports how far the job has got as a percentage, replacing what it reported before.
     *
     * @param percent from 0 to 100
     * @throws IllegalArgumentException if it is out of range
     */
    public void progress(int percent) {
        if (percent < 0 || percent > 100) {
            throw new IllegalArgumentException("a percentage is from 0 to 100, got " + percent);
        }
        output.progress(percent, 100);
    }

    /**
     * Returns the context of the job running on this thread.
     *
     * @return the context, or empty when the thread is not running a job
     */
    public static Optional<JobContext> current() {
        return CURRENT.isBound() ? Optional.of(CURRENT.get()) : Optional.empty();
    }

    /**
     * Runs {@code op} with this context as {@link #current()}, then restores the previous one. Job
     * servers use it to run a job; tests can use it to run code that reads the current context.
     *
     * @param <R> the result type
     * @param <X> the exception type {@code op} may throw
     * @param op the code to run
     * @return what {@code op} returns
     * @throws X whatever {@code op} throws
     */
    public <R, X extends Throwable> R call(ScopedValue.CallableOp<? extends R, X> op) throws X {
        Objects.requireNonNull(op, "op");
        return ScopedValue.where(CURRENT, this).call(op);
    }
}
