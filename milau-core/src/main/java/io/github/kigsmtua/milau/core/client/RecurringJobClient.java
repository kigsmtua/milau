package io.github.kigsmtua.milau.core.client;

import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import io.github.kigsmtua.milau.core.lambda.JobLambdas;
import io.github.kigsmtua.milau.core.lambda.MethodCall;
import io.github.kigsmtua.milau.core.lambda.UnsupportedJobLambdaException;
import io.github.kigsmtua.milau.core.recurring.MissedRunPolicy;
import io.github.kigsmtua.milau.core.recurring.RecurringJob;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import io.github.kigsmtua.milau.core.storage.Page;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.core.storage.RecurringJobNotFoundException;
import io.github.kigsmtua.milau.core.storage.RecurringJobStorage;
import java.io.Serializable;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;

/**
 * Creates, updates, triggers and deletes recurring jobs. The master background job server makes
 * their runs when they are due.
 *
 * <pre>{@code
 * RecurringJobClient recurring = new RecurringJobClient(storage);
 * recurring.createOrUpdate("reports.daily",
 *         Schedule.cron("0 9 * * MON-FRI", ZoneId.of("Africa/Nairobi")), new DailyReport("sales"));
 * recurring.createOrUpdate("inventory.sync", Schedule.every(Duration.ofMinutes(15)), new SyncInventory(),
 *         JobOptions.defaults().withQueue("sync"), MissedRunPolicy.SKIP);
 * recurring.trigger("reports.daily"); // one run now, outside the schedule
 * recurring.delete("inventory.sync");
 * }</pre>
 *
 * <p>A recurring job can also be a lambda that calls one method, as with
 * {@link JobClient#enqueue(JobLambda)}. Its arguments are computed once, when it is created or
 * updated, and every run gets the same ones:
 *
 * <pre>{@code
 * recurring.createOrUpdate("reports.daily", Schedule.cron("0 9 * * *", zone), () -> reports.rebuild("sales"));
 * recurring.createOrUpdate("cache.evict", Schedule.every(Duration.ofMinutes(5)), Cache.class, Cache::evictExpired);
 * }</pre>
 *
 * <p>A recurring job is identified by its id. Creating one again with the same definition changes
 * nothing, so it is safe to do on every application start. Thread-safe.
 */
public final class RecurringJobClient {

    private final RecurringJobStorage storage;
    private final JsonMapper jsonMapper;
    private final Clock clock;

    /**
     * Creates a client that writes args with {@link JacksonJsonMapper} and stamps triggered runs with
     * the system clock.
     *
     * @param storage where recurring jobs are stored
     */
    public RecurringJobClient(RecurringJobStorage storage) {
        this(storage, new JacksonJsonMapper(), Clock.systemUTC());
    }

    /**
     * Creates a client.
     *
     * @param storage where recurring jobs are stored
     * @param jsonMapper writes requests as JSON args
     * @param clock stamps the ids and creation times of triggered runs
     */
    public RecurringJobClient(RecurringJobStorage storage, JsonMapper jsonMapper, Clock clock) {
        this.storage = Objects.requireNonNull(storage, "storage");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Creates or updates a recurring job with the default options and missed-run policy.
     *
     * @param id the recurring job's stable id
     * @param schedule when it runs
     * @param request the arguments of every run
     * @return the recurring job as stored
     */
    public RecurringJob createOrUpdate(String id, Schedule schedule, JobRequest request) {
        return createOrUpdate(id, schedule, request, JobOptions.defaults());
    }

    /**
     * Creates or updates a recurring job with the default missed-run policy,
     * {@link MissedRunPolicy#RUN_ONCE}.
     *
     * @param id the recurring job's stable id
     * @param schedule when it runs
     * @param request the arguments of every run
     * @param options the queue, name, labels, metadata and retry limit of every run
     * @return the recurring job as stored
     */
    public RecurringJob createOrUpdate(String id, Schedule schedule, JobRequest request, JobOptions options) {
        return createOrUpdate(id, schedule, request, options, MissedRunPolicy.RUN_ONCE);
    }

    /**
     * Creates or updates a recurring job. If one with this id exists and the definition is the same,
     * nothing changes. If its schedule changed, the next run moves to the new schedule's first slot
     * from now.
     *
     * @param id the recurring job's stable id
     * @param schedule when it runs
     * @param request the arguments of every run
     * @param options the queue, name, labels, metadata and retry limit of every run
     * @param missedRunPolicy what to do about runs missed while no server was scheduling
     * @return the recurring job as stored
     */
    public RecurringJob createOrUpdate(String id, Schedule schedule, JobRequest request, JobOptions options,
            MissedRunPolicy missedRunPolicy) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(options, "options");
        String type = JobRequest.typeOf(request.getClass());
        return storage.saveRecurringJob(new RecurringJobDefinition(
                id,
                schedule,
                type,
                options.queue(),
                Objects.requireNonNullElse(options.name(), type),
                jsonMapper.toJson(request),
                options.labels(),
                options.metadata(),
                options.maxRetries(),
                missedRunPolicy));
    }

    /**
     * Creates or updates a recurring job from a full definition.
     *
     * @param definition what runs and when
     * @return the recurring job as stored
     */
    public RecurringJob createOrUpdate(RecurringJobDefinition definition) {
        return storage.saveRecurringJob(Objects.requireNonNull(definition, "definition"));
    }

    /**
     * Runs a recurring job once now, outside its schedule: creates an ENQUEUED run. Its schedule is
     * not affected.
     *
     * @param id the recurring job's id
     * @return the id of the new run
     * @throws RecurringJobNotFoundException if there is no recurring job with this id
     */
    public JobId trigger(String id) {
        RecurringJob recurringJob = find(id).orElseThrow(() -> new RecurringJobNotFoundException(id));
        return storage.create(recurringJob.definition().newTriggeredRun(clock)).id();
    }

    /**
     * Deletes a recurring job, so no more runs are made. Runs already made still run.
     *
     * @param id the recurring job's id
     * @return {@code true} if it existed
     */
    public boolean delete(String id) {
        return storage.deleteRecurringJob(Objects.requireNonNull(id, "id"));
    }

    /**
     * Reads a recurring job.
     *
     * @param id its id
     * @return the recurring job, or empty if there is none
     */
    public Optional<RecurringJob> find(String id) {
        return storage.findRecurringJob(Objects.requireNonNull(id, "id"));
    }

    /**
     * Reads one page of the recurring jobs, ordered by id.
     *
     * @param page which page
     * @return the page
     */
    public Page<RecurringJob> list(PageRequest page) {
        return storage.findRecurringJobs(page);
    }

    // ------------------------------------------------------------------ lambda jobs

    /**
     * Creates or updates a recurring job that calls one method, with the default options and
     * missed-run policy. The lambda's arguments are computed now and stored; every run gets them.
     *
     * @param id the recurring job's stable id
     * @param schedule when it runs
     * @param job the call every run makes, such as {@code () -> reports.rebuild("sales")}
     * @return the recurring job as stored
     * @throws UnsupportedJobLambdaException if the lambda is not one method call Milau can store
     */
    public RecurringJob createOrUpdate(String id, Schedule schedule, JobLambda job) {
        return createOrUpdate(id, schedule, job, JobOptions.defaults());
    }

    /**
     * Creates or updates a recurring job that calls one method, with the default missed-run policy,
     * {@link MissedRunPolicy#RUN_ONCE}.
     *
     * @param id the recurring job's stable id
     * @param schedule when it runs
     * @param job the call every run makes
     * @param options the queue, name, labels, metadata and retry limit of every run
     * @return the recurring job as stored
     * @throws UnsupportedJobLambdaException if the lambda is not one method call Milau can store
     */
    public RecurringJob createOrUpdate(String id, Schedule schedule, JobLambda job, JobOptions options) {
        return createOrUpdate(id, schedule, job, options, MissedRunPolicy.RUN_ONCE);
    }

    /**
     * Creates or updates a recurring job that calls one method. If one with this id exists and the
     * definition, arguments included, is the same, nothing changes.
     *
     * @param id the recurring job's stable id
     * @param schedule when it runs
     * @param job the call every run makes
     * @param options the queue, name, labels, metadata and retry limit of every run
     * @param missedRunPolicy what to do about runs missed while no server was scheduling
     * @return the recurring job as stored
     * @throws UnsupportedJobLambdaException if the lambda is not one method call Milau can store
     */
    public RecurringJob createOrUpdate(String id, Schedule schedule, JobLambda job, JobOptions options,
            MissedRunPolicy missedRunPolicy) {
        return saveLambda(id, schedule, job, options, missedRunPolicy);
    }

    /**
     * Creates or updates a recurring job that calls one method of a service the server resolves, with
     * the default options and missed-run policy.
     *
     * @param <S> the service type
     * @param id the recurring job's stable id
     * @param schedule when it runs
     * @param service the service type, which types the lambda's parameter
     * @param job the call every run makes on the service
     * @return the recurring job as stored
     * @throws UnsupportedJobLambdaException if the lambda is not one method call Milau can store
     */
    public <S> RecurringJob createOrUpdate(String id, Schedule schedule, Class<S> service, IocJobLambda<S> job) {
        return createOrUpdate(id, schedule, service, job, JobOptions.defaults());
    }

    /**
     * Creates or updates a recurring job that calls one method of a service the server resolves, with
     * the default missed-run policy, {@link MissedRunPolicy#RUN_ONCE}.
     *
     * @param <S> the service type
     * @param id the recurring job's stable id
     * @param schedule when it runs
     * @param service the service type, which types the lambda's parameter
     * @param job the call every run makes on the service
     * @param options the queue, name, labels, metadata and retry limit of every run
     * @return the recurring job as stored
     * @throws UnsupportedJobLambdaException if the lambda is not one method call Milau can store
     */
    public <S> RecurringJob createOrUpdate(String id, Schedule schedule, Class<S> service, IocJobLambda<S> job,
            JobOptions options) {
        return createOrUpdate(id, schedule, service, job, options, MissedRunPolicy.RUN_ONCE);
    }

    /**
     * Creates or updates a recurring job that calls one method of a service the server resolves.
     *
     * @param <S> the service type
     * @param id the recurring job's stable id
     * @param schedule when it runs
     * @param service the service type, which types the lambda's parameter
     * @param job the call every run makes on the service
     * @param options the queue, name, labels, metadata and retry limit of every run
     * @param missedRunPolicy what to do about runs missed while no server was scheduling
     * @return the recurring job as stored
     * @throws UnsupportedJobLambdaException if the lambda is not one method call Milau can store
     */
    public <S> RecurringJob createOrUpdate(String id, Schedule schedule, Class<S> service, IocJobLambda<S> job,
            JobOptions options, MissedRunPolicy missedRunPolicy) {
        Objects.requireNonNull(service, "service");
        return saveLambda(id, schedule, job, options, missedRunPolicy);
    }

    private RecurringJob saveLambda(String id, Schedule schedule, Serializable job, JobOptions options,
            MissedRunPolicy missedRunPolicy) {
        Objects.requireNonNull(job, "job");
        Objects.requireNonNull(options, "options");
        MethodCall call = JobLambdas.toMethodCall(job, jsonMapper);
        return storage.saveRecurringJob(new RecurringJobDefinition(
                id,
                schedule,
                MethodCall.JOB_TYPE,
                options.queue(),
                Objects.requireNonNullElse(options.name(), call.displayName()),
                call.toArgs(jsonMapper),
                options.labels(),
                options.metadata(),
                options.maxRetries(),
                missedRunPolicy));
    }
}
