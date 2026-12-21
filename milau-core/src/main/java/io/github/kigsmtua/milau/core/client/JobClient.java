package io.github.kigsmtua.milau.core.client;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobDescriptor;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import io.github.kigsmtua.milau.core.lambda.JobLambdas;
import io.github.kigsmtua.milau.core.lambda.MethodCall;
import io.github.kigsmtua.milau.core.lambda.UnsupportedJobLambdaException;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import java.io.Serializable;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * Creates jobs: the entry point applications use.
 *
 * <pre>{@code
 * JobClient client = new JobClient(storage);
 * JobId now = client.enqueue(new SendWelcomeEmail(42));
 * JobId later = client.schedule(Instant.parse("2027-01-01T09:00:00Z"), new SendWelcomeEmail(43),
 *         JobOptions.defaults().withQueue("emails").withMaxRetries(3));
 * List<JobId> many = client.enqueueAll(users.stream().map(u -> new SendWelcomeEmail(u.id())).toList());
 * }</pre>
 *
 * <p>The request's {@link JobType} becomes the job type and the request, written as JSON, becomes
 * the job's args.
 *
 * <p>A job can also be a lambda that calls one method, without a request class or handler:
 *
 * <pre>{@code
 * client.enqueue(() -> mailer.sendWelcome(userId, "en-GB"));         // a JobLambda
 * client.enqueue(Mailer.class, mailer -> mailer.sendWelcome(userId, "en-GB")); // an IocJobLambda
 * client.<Mailer>enqueue(mailer -> mailer.sendWelcome(userId, "en-GB"));
 * client.schedule(Instant.parse("2027-01-01T09:00:00Z"), Reports::rebuildAll);
 * }</pre>
 *
 * <p>The method, its parameter types and the arguments' JSON are stored as a job of type
 * {@value MethodCall#JOB_TYPE}, named after the method; the object the method is called on is not
 * stored, only its type, and a background job server's
 * {@link io.github.kigsmtua.milau.core.lambda.JobActivator} supplies one. A lambda that does anything but
 * call one method with captured variables, constants or their fields as arguments is rejected with an
 * {@link UnsupportedJobLambdaException}. See {@link JobLambdas}.
 *
 * <p>Thread-safe.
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
     * Creates many jobs that are ready to run now, with the default options, in one storage call.
     *
     * @param requests the jobs' arguments, one job each; possibly none
     * @return the new jobs' ids, in the order of the requests
     */
    public List<JobId> enqueueAll(Collection<? extends JobRequest> requests) {
        return enqueueAll(requests, JobOptions.defaults());
    }

    /**
     * Creates many jobs that are ready to run now, with the same options, in one storage call: every
     * job is stored, or none is. Much faster than calling {@link #enqueue(JobRequest, JobOptions)}
     * once per job; the PostgreSQL provider stores them with batched inserts.
     *
     * @param requests the jobs' arguments, one job each; possibly none
     * @param options the queue, name, labels, metadata and retry limit of every job
     * @return the new jobs' ids, in the order of the requests
     */
    public List<JobId> enqueueAll(Collection<? extends JobRequest> requests, JobOptions options) {
        Objects.requireNonNull(requests, "requests");
        Objects.requireNonNull(options, "options");
        List<Job> jobs = requests.stream().map(request -> Job.enqueued(describe(request, options))).toList();
        return storage.createAll(jobs).stream().map(Job::id).toList();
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

    // ------------------------------------------------------------------ lambda jobs

    /**
     * Creates a job that calls one method, ready to run now, with the default options.
     *
     * @param job the call, such as {@code () -> mailer.sendWelcome(userId)}
     * @return the new job's id
     * @throws UnsupportedJobLambdaException if the lambda is not one method call Milau can store
     */
    public JobId enqueue(JobLambda job) {
        return enqueue(job, JobOptions.defaults());
    }

    /**
     * Creates a job that calls one method, ready to run now. The default name is the method's, such
     * as {@code Mailer.sendWelcome}.
     *
     * @param job the call, such as {@code () -> mailer.sendWelcome(userId)}
     * @param options the job's queue, name, labels, metadata and retry limit
     * @return the new job's id
     * @throws UnsupportedJobLambdaException if the lambda is not one method call Milau can store
     */
    public JobId enqueue(JobLambda job, JobOptions options) {
        return storage.create(Job.enqueued(describeLambda(job, options))).id();
    }

    /**
     * Creates a job that calls one method of a service the server resolves, ready to run now, with the
     * default options. Name the service type with a type witness:
     * {@code client.<Mailer>enqueue(m -> m.sendWelcome(userId))}.
     *
     * @param <S> the service type
     * @param job the call on the service
     * @return the new job's id
     * @throws UnsupportedJobLambdaException if the lambda is not one method call Milau can store
     */
    public <S> JobId enqueue(IocJobLambda<S> job) {
        return enqueue(job, JobOptions.defaults());
    }

    /**
     * Creates a job that calls one method of a service the server resolves, ready to run now.
     *
     * @param <S> the service type
     * @param job the call on the service
     * @param options the job's queue, name, labels, metadata and retry limit
     * @return the new job's id
     * @throws UnsupportedJobLambdaException if the lambda is not one method call Milau can store
     */
    public <S> JobId enqueue(IocJobLambda<S> job, JobOptions options) {
        return storage.create(Job.enqueued(describeLambda(job, options))).id();
    }

    /**
     * Creates a job that calls one method of a service the server resolves, ready to run now, with the
     * default options: {@code client.enqueue(Mailer.class, m -> m.sendWelcome(userId))}.
     *
     * @param <S> the service type
     * @param service the service type, which types the lambda's parameter
     * @param job the call on the service
     * @return the new job's id
     * @throws UnsupportedJobLambdaException if the lambda is not one method call Milau can store
     */
    public <S> JobId enqueue(Class<S> service, IocJobLambda<S> job) {
        return enqueue(service, job, JobOptions.defaults());
    }

    /**
     * Creates a job that calls one method of a service the server resolves, ready to run now.
     *
     * @param <S> the service type
     * @param service the service type, which types the lambda's parameter
     * @param job the call on the service
     * @param options the job's queue, name, labels, metadata and retry limit
     * @return the new job's id
     * @throws UnsupportedJobLambdaException if the lambda is not one method call Milau can store
     */
    public <S> JobId enqueue(Class<S> service, IocJobLambda<S> job, JobOptions options) {
        Objects.requireNonNull(service, "service");
        return enqueue(job, options);
    }

    /**
     * Creates a job that calls one method and becomes ready to run at {@code at}, with the default
     * options. A time in the past makes the job ready at once.
     *
     * @param at when the job becomes ready
     * @param job the call, such as {@code () -> mailer.sendWelcome(userId)}
     * @return the new job's id
     * @throws UnsupportedJobLambdaException if the lambda is not one method call Milau can store
     */
    public JobId schedule(Instant at, JobLambda job) {
        return schedule(at, job, JobOptions.defaults());
    }

    /**
     * Creates a job that calls one method and becomes ready to run at {@code at}. A time in the past
     * makes the job ready at once.
     *
     * @param at when the job becomes ready
     * @param job the call, such as {@code () -> mailer.sendWelcome(userId)}
     * @param options the job's queue, name, labels, metadata and retry limit
     * @return the new job's id
     * @throws UnsupportedJobLambdaException if the lambda is not one method call Milau can store
     */
    public JobId schedule(Instant at, JobLambda job, JobOptions options) {
        Objects.requireNonNull(at, "at");
        return storage.create(Job.scheduled(describeLambda(job, options), at)).id();
    }

    /**
     * Creates a job that calls one method of a service the server resolves and becomes ready to run at
     * {@code at}, with the default options.
     *
     * @param <S> the service type
     * @param at when the job becomes ready
     * @param job the call on the service
     * @return the new job's id
     * @throws UnsupportedJobLambdaException if the lambda is not one method call Milau can store
     */
    public <S> JobId schedule(Instant at, IocJobLambda<S> job) {
        return schedule(at, job, JobOptions.defaults());
    }

    /**
     * Creates a job that calls one method of a service the server resolves and becomes ready to run at
     * {@code at}.
     *
     * @param <S> the service type
     * @param at when the job becomes ready
     * @param job the call on the service
     * @param options the job's queue, name, labels, metadata and retry limit
     * @return the new job's id
     * @throws UnsupportedJobLambdaException if the lambda is not one method call Milau can store
     */
    public <S> JobId schedule(Instant at, IocJobLambda<S> job, JobOptions options) {
        Objects.requireNonNull(at, "at");
        return storage.create(Job.scheduled(describeLambda(job, options), at)).id();
    }

    /**
     * Creates a job that calls one method of a service the server resolves and becomes ready to run at
     * {@code at}, with the default options.
     *
     * @param <S> the service type
     * @param at when the job becomes ready
     * @param service the service type, which types the lambda's parameter
     * @param job the call on the service
     * @return the new job's id
     * @throws UnsupportedJobLambdaException if the lambda is not one method call Milau can store
     */
    public <S> JobId schedule(Instant at, Class<S> service, IocJobLambda<S> job) {
        return schedule(at, service, job, JobOptions.defaults());
    }

    /**
     * Creates a job that calls one method of a service the server resolves and becomes ready to run at
     * {@code at}.
     *
     * @param <S> the service type
     * @param at when the job becomes ready
     * @param service the service type, which types the lambda's parameter
     * @param job the call on the service
     * @param options the job's queue, name, labels, metadata and retry limit
     * @return the new job's id
     * @throws UnsupportedJobLambdaException if the lambda is not one method call Milau can store
     */
    public <S> JobId schedule(Instant at, Class<S> service, IocJobLambda<S> job, JobOptions options) {
        Objects.requireNonNull(service, "service");
        return schedule(at, job, options);
    }

    private JobDescriptor describeLambda(Serializable job, JobOptions options) {
        Objects.requireNonNull(job, "job");
        Objects.requireNonNull(options, "options");
        MethodCall call = JobLambdas.toMethodCall(job, jsonMapper);
        return new JobDescriptor(
                JobId.newId(clock),
                MethodCall.JOB_TYPE,
                options.queue(),
                Objects.requireNonNullElse(options.name(), call.displayName()),
                call.toArgs(jsonMapper),
                options.labels(),
                options.metadata(),
                options.maxRetries(),
                clock.instant());
    }
}
