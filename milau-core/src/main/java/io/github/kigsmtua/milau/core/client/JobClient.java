package io.github.kigsmtua.milau.core.client;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobDescriptor;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;

/**
 * Creates jobs: the entry point applications use.
 *
 * <pre>{@code
 * JobClient client = new JobClient(storage);
 * JobId now = client.enqueue(new SendWelcomeEmail(42));
 * JobId later = client.schedule(Instant.parse("2027-01-01T09:00:00Z"), new SendWelcomeEmail(43),
 *         JobOptions.defaults().withQueue("emails").withMaxRetries(3));
 * }</pre>
 *
 * <p>The request's {@link JobType} becomes the job type and the request, written as JSON, becomes
 * the job's args. Thread-safe.
 */
public final class JobClient {

    private final JobStorage storage;
    private final JsonMapper jsonMapper;
    private final Clock clock;

    /**
     * Creates a client that writes args with {@link JacksonJsonMapper} and stamps jobs with the
     * system clock.
     *
     * @param storage where jobs are stored
     */
    public JobClient(JobStorage storage) {
        this(storage, new JacksonJsonMapper(), Clock.systemUTC());
    }

    /**
     * Creates a client.
     *
     * @param storage where jobs are stored
     * @param jsonMapper writes requests as JSON args
     * @param clock stamps job ids and creation times
     */
    public JobClient(JobStorage storage, JsonMapper jsonMapper, Clock clock) {
        this.storage = Objects.requireNonNull(storage, "storage");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Creates a job that is ready to run now, with the default options.
     *
     * @param request the job's arguments
     * @return the new job's id
     */
    public JobId enqueue(JobRequest request) {
        return enqueue(request, JobOptions.defaults());
    }

    /**
     * Creates a job that is ready to run now.
     *
     * @param request the job's arguments
     * @param options the job's queue, name, labels, metadata and retry limit
     * @return the new job's id
     */
    public JobId enqueue(JobRequest request, JobOptions options) {
        return storage.create(Job.enqueued(describe(request, options))).id();
    }

    /**
     * Creates a job that becomes ready to run at {@code at}, with the default options. A time in the
     * past makes the job ready at once.
     *
     * @param at when the job becomes ready
     * @param request the job's arguments
     * @return the new job's id
     */
    public JobId schedule(Instant at, JobRequest request) {
        return schedule(at, request, JobOptions.defaults());
    }

    /**
     * Creates a job that becomes ready to run at {@code at}. A time in the past makes the job ready at
     * once.
     *
     * @param at when the job becomes ready
     * @param request the job's arguments
     * @param options the job's queue, name, labels, metadata and retry limit
     * @return the new job's id
     */
    public JobId schedule(Instant at, JobRequest request, JobOptions options) {
        Objects.requireNonNull(at, "at");
        return storage.create(Job.scheduled(describe(request, options), at)).id();
    }

    private JobDescriptor describe(JobRequest request, JobOptions options) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(options, "options");
        String type = JobRequest.typeOf(request.getClass());
        return new JobDescriptor(
                JobId.newId(clock),
                type,
                options.queue(),
                Objects.requireNonNullElse(options.name(), type),
                jsonMapper.toJson(request),
                options.labels(),
                options.metadata(),
                options.maxRetries(),
                clock.instant());
    }
}
