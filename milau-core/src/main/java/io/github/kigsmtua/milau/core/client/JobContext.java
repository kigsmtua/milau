package io.github.kigsmtua.milau.core.client;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobId;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * What a {@link JobHandler} can know about the job it is running.
 *
 * <p>The handler receives its context as an argument. Code the handler calls can read the same
 * context with {@link #current()}, without it being passed down: while a background job server runs
 * a job, the context is bound to the worker thread in a {@link ScopedValue}.
 *
 * <pre>{@code
 * JobContext.current().ifPresent(job -> log.info("attempt {} of job {}", job.attempt(), job.jobId()));
 * }</pre>
 *
 * @param jobId the job's id
 * @param type the job type
 * @param name the job's name
 * @param attempt the current attempt, counting from 1
 * @param maxRetries how many times a failed job may be retried
 * @param labels the job's labels
 * @param metadata the job's metadata
 */
public record JobContext(
        JobId jobId,
        String type,
        String name,
        int attempt,
        int maxRetries,
        List<String> labels,
        Map<String, String> metadata) {

    private static final ScopedValue<JobContext> CURRENT = ScopedValue.newInstance();

    /** Requires every field and makes defensive copies. */
    public JobContext {
        Objects.requireNonNull(jobId, "jobId");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(name, "name");
        labels = List.copyOf(labels);
        metadata = Map.copyOf(metadata);
    }

    /**
     * Describes a job.
     *
     * @param job the job being run
     * @return its context
     */
    public static JobContext of(Job job) {
        return new JobContext(
                job.id(), job.type(), job.name(), job.attempt(), job.maxRetries(), job.labels(),
                job.metadata());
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
