package io.github.kigsmtua.milau.dashboard.api;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import io.github.kigsmtua.milau.core.json.JsonMapperException;
import io.github.kigsmtua.milau.core.recurring.RecurringJob;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import io.github.kigsmtua.milau.core.schedule.CronSchedule;
import io.github.kigsmtua.milau.core.schedule.IntervalSchedule;
import io.github.kigsmtua.milau.core.storage.JobNotFoundException;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.JobVersionConflictException;
import io.github.kigsmtua.milau.core.storage.Page;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.core.storage.RecurringJobStorage;
import java.time.Clock;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * The dashboard's operations, independent of any HTTP server: overview counts, jobs by state, one
 * job's detail, requeueing and deleting jobs, recurring jobs and servers. Every answer is a plain
 * record whose JSON form is the REST API {@link io.github.kigsmtua.milau.dashboard.MilauDashboard}
 * serves, version {@value #API_VERSION}.
 *
 * <pre>{@code
 * DashboardApi api = new DashboardApi(storage);
 * Overview overview = api.overview();
 * JobPage failed = api.jobs(JobState.FAILED, 0, 20, DashboardApi.Order.NEWEST);
 * api.requeue(failed.items().getFirst().id(), "alice");
 * }</pre>
 *
 * <p>A refused request throws a {@link DashboardApiException} whose {@linkplain DashboardApiException#reason()
 * reason} maps to an HTTP status. A read-only API refuses every change. Changes are made with the
 * storage SPI's optimistic versioning: when a job changes between the read and the write, the change
 * is tried again on the new version, a few times, and is refused if the job's new state does not
 * allow it.
 *
 * <p>Thread-safe.
 */
public final class DashboardApi {

    /** The API version, which is also the path prefix of the REST API: {@code /api/v1}. */
    public static final String API_VERSION = "v1";

    /** The page size a client gets when it asks for none. */
    public static final int DEFAULT_PAGE_SIZE = 20;

    /** The most job ids one bulk action takes. */
    public static final int MAX_BULK_IDS = PageRequest.MAX_LIMIT;

    /** How many times a change is tried when the job keeps changing under it. */
    private static final int MAX_TRIES = 3;

    /** How many times a newest-first page is read when the number of jobs in its state keeps changing. */
    private static final int NEWEST_PAGE_ATTEMPTS = 3;

    /** The order jobs are listed in. */
    public enum Order {

        /** Most recently created first. */
        NEWEST,

        /** Earliest created first. */
        OLDEST
    }

    private final JobStorage storage;
    private final RecurringJobStorage recurringStorage;
    private final JsonMapper jsonMapper;
    private final Clock clock;
    private final boolean readOnly;

    /**
     * Creates an API that allows changes, reads job arguments with {@link JacksonJsonMapper} and
     * stamps triggered runs with the system clock.
     *
     * @param storage the storage to read and change; a {@link RecurringJobStorage} also gives
     *     recurring jobs
     */
    public DashboardApi(JobStorage storage) {
        this(storage, new JacksonJsonMapper(), Clock.systemUTC(), false);
    }

    /**
     * Creates an API.
     *
     * @param storage the storage to read and change; a {@link RecurringJobStorage} also gives
     *     recurring jobs
     * @param jsonMapper reads job arguments, which are JSON text, into JSON values
     * @param clock stamps the overview and the runs of triggered recurring jobs
     * @param readOnly whether to refuse every change
     */
    public DashboardApi(JobStorage storage, JsonMapper jsonMapper, Clock clock, boolean readOnly) {
        this.storage = Objects.requireNonNull(storage, "storage");
        this.recurringStorage = storage instanceof RecurringJobStorage recurring ? recurring : null;
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.readOnly = readOnly;
    }

    /**
     * Tells whether every change is refused.
     *
     * @return {@code true} if the API is read-only
     */
    public boolean isReadOnly() {
        return readOnly;
    }

    /**
     * Says what a client needs to know before it shows anything.
     *
     * @param user the signed-in user, or {@code null} when there is no authentication
     * @return the API version, whether it is read-only and whether recurring jobs are kept
     */
    public DashboardInfo info(String user) {
        return new DashboardInfo(API_VERSION, readOnly, recurringStorage != null, user);
    }

    /**
     * Counts the jobs in each state, the servers and the recurring jobs. The counts are read at the
     * same time, each on its own virtual thread, so the overview costs about one storage round trip.
     *
     * @return the counts
     */
    public Overview overview() {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var counts = new EnumMap<JobState, Future<Long>>(JobState.class);
            for (JobState state : JobState.values()) {
                counts.put(state, executor.submit(() -> storage.findByState(state, PageRequest.first(1)).total()));
            }
            Future<Integer> servers = executor.submit(() -> storage.findServers().size());
            Future<Long> recurringJobs = recurringStorage == null
                    ? null
                    : executor.submit(() -> recurringStorage.findRecurringJobs(PageRequest.first(1)).total());

            var jobs = new LinkedHashMap<String, Long>();
            counts.forEach((state, count) -> jobs.put(state.name(), join(count)));
            return new Overview(
                    clock.instant().toString(),
                    jobs,
                    join(servers),
                    recurringJobs == null ? null : join(recurringJobs));
        }
    }

    /**
     * Reads one page of the jobs in a state.
     *
     * @param state the state to list
     * @param offset how many jobs to skip, in {@code order}
     * @param limit the page size, from 1 to {@link PageRequest#MAX_LIMIT}
     * @param order newest or oldest first, by creation
     * @return the page, with the number of jobs in the state
     * @throws DashboardApiException {@link DashboardApiException.Reason#BAD_REQUEST} if the offset or
     *     limit is out of range
     */
    public JobPage jobs(JobState state, int offset, int limit, Order order) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(order, "order");
        requirePage(offset, limit);
        if (order == Order.OLDEST) {
            Page<Job> page = storage.findByState(state, new PageRequest(offset, limit));
            return jobPage(state, order, offset, limit, page.total(), page.items());
        }
        // Storage lists oldest first, so the newest page is read from the end of that order.
        // The window depends on the total, so it is read again while jobs enter or leave the state.
        long total = storage.findByState(state, PageRequest.first(1)).total();
        for (int attempt = 1; ; attempt++) {
            long end = total - offset;
            if (end <= 0) {
                return jobPage(state, order, offset, limit, total, List.of());
            }
            long start = Math.max(0, end - limit);
            if (start > Integer.MAX_VALUE) {
                throw new DashboardApiException(DashboardApiException.Reason.BAD_REQUEST,
                        "too many " + state + " jobs to list newest first from offset " + offset + "; list oldest first");
            }
            Page<Job> page = storage.findByState(state, new PageRequest((int) start, (int) (end - start)));
            if (page.total() == total || attempt == NEWEST_PAGE_ATTEMPTS) {
                return jobPage(state, order, offset, limit, page.total(), page.items().reversed());
            }
            total = page.total();
        }
    }

    /**
     * Reads everything about one job.
     *
     * @param id the job's id
     * @return the job's detail
     * @throws DashboardApiException {@link DashboardApiException.Reason#BAD_REQUEST} if the id is not
     *     a UUIDv7, {@link DashboardApiException.Reason#NOT_FOUND} if there is no such job
     */
    public JobDetail job(String id) {
        JobId jobId = parseJobId(id);
        return detail(storage.find(jobId).orElseThrow(() -> jobNotFound(id)));
    }

    /**
     * Reads a job's log, oldest line first.
     *
     * @param id the job's id
     * @param after reads only lines with a higher sequence; 0 reads from the oldest line kept
     * @param limit the most lines to return, from 1 to {@link PageRequest#MAX_LIMIT}, which is enough
     *     for every line a job keeps
     * @return the lines, possibly none
     * @throws DashboardApiException {@link DashboardApiException.Reason#BAD_REQUEST} if the id is not
     *     a UUIDv7 or a number is out of range, {@link DashboardApiException.Reason#NOT_FOUND} if there
     *     is no such job
     */
    public JobLog log(String id, long after, int limit) {
        JobId jobId = parseJobId(id);
        if (after < 0 || limit < 1 || limit > PageRequest.MAX_LIMIT) {
            throw new DashboardApiException(DashboardApiException.Reason.BAD_REQUEST,
                    "after must not be negative and limit must be 1 to " + PageRequest.MAX_LIMIT
                            + ", got after " + after + " and limit " + limit);
        }
        List<LogLineView> lines = logLines(jobId, after, limit);
        if (lines.isEmpty() && storage.find(jobId).isEmpty()) {
            throw jobNotFound(id);
        }
        return new JobLog(jobId.toString(), lines);
    }

    /**
     * Reads what changes about a job while it runs, for a client that follows it.
     *
     * @param id the job's id
     * @param after the sequence of the last log line the client has, or 0
     * @return the job's state and progress and every later log line, or empty if there is no such job
     * @throws DashboardApiException {@link DashboardApiException.Reason#BAD_REQUEST} if the id is not
     *     a UUIDv7
     */
    public Optional<JobUpdate> jobUpdate(String id, long after) {
        JobId jobId = parseJobId(id);
        // The job is read first: a server stores a job's last lines before its outcome, so an update
        // that shows a finished job also has its whole log.
        return storage.find(jobId).map(job -> new JobUpdate(jobId.toString(), job.state().name(), job.version(),
                progress(job), logLines(jobId, after, PageRequest.MAX_LIMIT)));
    }

    /**
     * Moves a job to ENQUEUED so it runs again as soon as a server claims it: a failed job is
     * retried, a succeeded or deleted one runs once more, and a scheduled one runs now.
     *
     * @param id the job's id
     * @param user who asks, recorded in the state history's reason; {@code null} if unknown
     * @return the job's detail after the change
     * @throws DashboardApiException {@link DashboardApiException.Reason#READ_ONLY} if the API is
     *     read-only, {@link DashboardApiException.Reason#NOT_FOUND} if there is no such job,
     *     {@link DashboardApiException.Reason#CONFLICT} if it is ENQUEUED or PROCESSING
     */
    public JobDetail requeue(String id, String user) {
        requireWritable();
        return detail(change(id, JobAction.REQUEUE, user));
    }

    /**
     * Moves a job to DELETED. A deleted job is kept, restorable with {@link #requeue}, until the
     * master server's retention removes it. Deleting a PROCESSING job makes its server stop it at
     * the next lease renewal.
     *
     * @param id the job's id
     * @param user who asks, recorded in the state history's reason; {@code null} if unknown
     * @return the job's detail after the change
     * @throws DashboardApiException {@link DashboardApiException.Reason#READ_ONLY} if the API is
     *     read-only, {@link DashboardApiException.Reason#NOT_FOUND} if there is no such job,
     *     {@link DashboardApiException.Reason#CONFLICT} if it is already DELETED
     */
    public JobDetail delete(String id, String user) {
        requireWritable();
        return detail(change(id, JobAction.DELETE, user));
    }

    /**
     * {@linkplain #requeue Requeues} many jobs, one by one. A job that cannot be requeued does not
     * stop the others.
     *
     * @param ids the jobs' ids, 1 to {@value #MAX_BULK_IDS}
     * @param user who asks; {@code null} if unknown
     * @return what happened to each job
     * @throws DashboardApiException {@link DashboardApiException.Reason#READ_ONLY} if the API is
     *     read-only, {@link DashboardApiException.Reason#BAD_REQUEST} if there are no ids or too many
     */
    public BulkResult requeueAll(List<String> ids, String user) {
        return bulk(ids, JobAction.REQUEUE, user);
    }

    /**
     * {@linkplain #delete Deletes} many jobs, one by one. A job that cannot be deleted does not stop
     * the others.
     *
     * @param ids the jobs' ids, 1 to {@value #MAX_BULK_IDS}
     * @param user who asks; {@code null} if unknown
     * @return what happened to each job
     * @throws DashboardApiException {@link DashboardApiException.Reason#READ_ONLY} if the API is
     *     read-only, {@link DashboardApiException.Reason#BAD_REQUEST} if there are no ids or too many
     */
    public BulkResult deleteAll(List<String> ids, String user) {
        return bulk(ids, JobAction.DELETE, user);
    }

    /**
     * Reads one page of the recurring jobs, ordered by id.
     *
     * @param offset how many recurring jobs to skip
     * @param limit the page size, from 1 to {@link PageRequest#MAX_LIMIT}
     * @return the page
     * @throws DashboardApiException {@link DashboardApiException.Reason#NOT_FOUND} if the storage keeps
     *     no recurring jobs, {@link DashboardApiException.Reason#BAD_REQUEST} if the offset or limit is
     *     out of range
     */
    public RecurringJobPage recurringJobs(int offset, int limit) {
        RecurringJobStorage recurring = requireRecurring();
        requirePage(offset, limit);
        Page<RecurringJob> page = recurring.findRecurringJobs(new PageRequest(offset, limit));
        return new RecurringJobPage(
                offset, limit, page.total(), page.items().stream().map(this::recurringView).toList());
    }

    /**
     * Reads one recurring job.
     *
     * @param id its id
     * @return the recurring job
     * @throws DashboardApiException {@link DashboardApiException.Reason#NOT_FOUND} if there is no such
     *     recurring job or the storage keeps none
     */
    public RecurringJobView recurringJob(String id) {
        return recurringView(findRecurring(id));
    }

    /**
     * Runs a recurring job once now, outside its schedule: creates an ENQUEUED run. Its schedule is
     * not affected.
     *
     * @param id the recurring job's id
     * @return the new run's id
     * @throws DashboardApiException {@link DashboardApiException.Reason#READ_ONLY} if the API is
     *     read-only, {@link DashboardApiException.Reason#NOT_FOUND} if there is no such recurring job
     */
    public TriggeredRun trigger(String id) {
        requireWritable();
        RecurringJob recurringJob = findRecurring(id);
        Job run = storage.create(recurringJob.definition().newTriggeredRun(clock));
        return new TriggeredRun(recurringJob.id(), run.id().toString());
    }

    /**
     * Deletes a recurring job, so no more runs are made. Runs already made are kept.
     *
     * @param id the recurring job's id
     * @throws DashboardApiException {@link DashboardApiException.Reason#READ_ONLY} if the API is
     *     read-only, {@link DashboardApiException.Reason#NOT_FOUND} if there is no such recurring job
     */
    public void deleteRecurringJob(String id) {
        requireWritable();
        Objects.requireNonNull(id, "id");
        if (!requireRecurring().deleteRecurringJob(id)) {
            throw recurringNotFound(id);
        }
    }

    /**
     * Reads every known background job server, the one storage first heard from first.
     *
     * @return the servers
     */
    public List<ServerView> servers() {
        return storage.findServers().stream().map(ServerView::of).toList();
    }

    // ------------------------------------------------------------------ changes

    /** A change the dashboard makes to a job, and the states it is allowed from. */
    private enum JobAction {
        REQUEUE("requeued") {
            @Override
            String refusal(Job job) {
                return switch (job.state()) {
                    case ENQUEUED -> "job " + job.id() + " is already ENQUEUED";
                    case PROCESSING -> "job " + job.id() + " is PROCESSING; delete it to stop it, then requeue it";
                    case SCHEDULED, SUCCEEDED, FAILED, DELETED -> null;
                };
            }

            @Override
            Job apply(JobStorage storage, Job job, String reason) {
                return storage.enqueue(job, reason);
            }
        },
        DELETE("deleted") {
            @Override
            String refusal(Job job) {
                return job.state() == JobState.DELETED ? "job " + job.id() + " is already DELETED" : null;
            }

            @Override
            Job apply(JobStorage storage, Job job, String reason) {
                return storage.delete(job, reason);
            }
        };

        private final String verb;

        JobAction(String verb) {
            this.verb = verb;
        }

        /** Says why the job's state does not allow the change, or returns {@code null} if it does. */
        abstract String refusal(Job job);

        abstract Job apply(JobStorage storage, Job job, String reason);

        String reason(String user) {
            return verb + " from the dashboard" + (user == null || user.isBlank() ? "" : " by " + user);
        }
    }

    private Job change(String id, JobAction action, String user) {
        JobId jobId = parseJobId(id);
        for (int tries = 1; ; tries++) {
            Job job = storage.find(jobId).orElseThrow(() -> jobNotFound(id));
            String refusal = action.refusal(job);
            if (refusal != null) {
                throw new DashboardApiException(DashboardApiException.Reason.CONFLICT, refusal);
            }
            try {
                return action.apply(storage, job, action.reason(user));
            } catch (JobVersionConflictException e) {
                if (tries == MAX_TRIES) {
                    throw new DashboardApiException(DashboardApiException.Reason.CONFLICT,
                            "job " + id + " kept changing; try again");
                }
            } catch (JobNotFoundException e) {
                throw jobNotFound(id);
            } catch (IllegalStateException e) {
                // Includes IllegalJobStateTransitionException: the job moved to a state the change is not allowed from.
                throw new DashboardApiException(DashboardApiException.Reason.CONFLICT, e.getMessage());
            }
        }
    }

    private BulkResult bulk(List<String> ids, JobAction action, String user) {
        requireWritable();
        Objects.requireNonNull(ids, "ids");
        if (ids.isEmpty() || ids.size() > MAX_BULK_IDS) {
            throw new DashboardApiException(DashboardApiException.Reason.BAD_REQUEST,
                    "give 1 to " + MAX_BULK_IDS + " job ids, got " + ids.size());
        }
        var results = new ArrayList<ActionResult>(ids.size());
        int changed = 0;
        for (String id : ids) {
            try {
                Job job = change(id, action, user);
                results.add(new ActionResult(id, true, job.state().name(), null));
                changed++;
            } catch (DashboardApiException e) {
                String state = e.reason() == DashboardApiException.Reason.CONFLICT ? currentState(id) : null;
                results.add(new ActionResult(id, false, state, e.getMessage()));
            }
        }
        return new BulkResult(changed, ids.size() - changed, results);
    }

    private String currentState(String id) {
        return storage.find(JobId.parse(id)).map(job -> job.state().name()).orElse(null);
    }

    // ------------------------------------------------------------------ views

    private JobDetail detail(Job job) {
        return new JobDetail(
                JobSummary.of(job),
                readJson(job.args()),
                job.metadata(),
                job.version(),
                job.lease() == null ? null : job.lease().expiresAt().toString(),
                progress(job),
                job.history().stream().map(HistoryEntry::of).toList(),
                !readOnly && JobAction.REQUEUE.refusal(job) == null,
                !readOnly && JobAction.DELETE.refusal(job) == null);
    }

    /** The progress of the job's latest run, or {@code null} if it reported none or the job waits to run again. */
    private ProgressView progress(Job job) {
        if (job.state() == JobState.SCHEDULED || job.state() == JobState.ENQUEUED) {
            return null;
        }
        return storage.findProgress(job.id())
                .filter(progress -> progress.run() == job.run())
                .map(ProgressView::of)
                .orElse(null);
    }

    private List<LogLineView> logLines(JobId id, long after, int limit) {
        return storage.findLog(id, after, limit).stream().map(LogLineView::of).toList();
    }

    private static JobPage jobPage(JobState state, Order order, int offset, int limit, long total, List<Job> jobs) {
        return new JobPage(state.name(), order.name().toLowerCase(Locale.ROOT), offset, limit, total,
                jobs.stream().map(JobSummary::of).toList());
    }

    private RecurringJobView recurringView(RecurringJob recurringJob) {
        RecurringJobDefinition definition = recurringJob.definition();
        String kind = switch (definition.schedule()) {
            case CronSchedule _ -> "cron";
            case IntervalSchedule _ -> "interval";
        };
        ZoneId zone = definition.schedule().zone();
        return new RecurringJobView(
                definition.id(),
                definition.name(),
                definition.type(),
                definition.queue(),
                kind,
                definition.schedule().expression(),
                zone == null ? null : zone.getId(),
                recurringJob.nextRunAt().toString(),
                definition.missedRunPolicy().name(),
                definition.labels(),
                definition.maxRetries(),
                readJson(definition.args()),
                recurringJob.createdAt().toString(),
                recurringJob.updatedAt().toString());
    }

    /** Reads stored JSON text as a JSON value; text that does not parse is shown as it is. */
    private Object readJson(String json) {
        try {
            return jsonMapper.fromJson(json, Object.class);
        } catch (JsonMapperException e) {
            return json;
        }
    }

    // ------------------------------------------------------------------ checks

    private void requireWritable() {
        if (readOnly) {
            throw new DashboardApiException(DashboardApiException.Reason.READ_ONLY, "the dashboard is read-only");
        }
    }

    private RecurringJobStorage requireRecurring() {
        if (recurringStorage == null) {
            throw new DashboardApiException(DashboardApiException.Reason.NOT_FOUND,
                    "this storage keeps no recurring jobs");
        }
        return recurringStorage;
    }

    private RecurringJob findRecurring(String id) {
        Objects.requireNonNull(id, "id");
        return requireRecurring().findRecurringJob(id).orElseThrow(() -> recurringNotFound(id));
    }

    private static void requirePage(int offset, int limit) {
        if (offset < 0 || limit < 1 || limit > PageRequest.MAX_LIMIT) {
            throw new DashboardApiException(DashboardApiException.Reason.BAD_REQUEST,
                    "offset must not be negative and limit must be 1 to " + PageRequest.MAX_LIMIT
                            + ", got offset " + offset + " and limit " + limit);
        }
    }

    private static JobId parseJobId(String id) {
        Objects.requireNonNull(id, "id");
        try {
            return JobId.parse(id);
        } catch (IllegalArgumentException e) {
            throw new DashboardApiException(DashboardApiException.Reason.BAD_REQUEST, "not a job id: " + id);
        }
    }

    private static DashboardApiException jobNotFound(String id) {
        return new DashboardApiException(DashboardApiException.Reason.NOT_FOUND, "no job " + id);
    }

    private static DashboardApiException recurringNotFound(String id) {
        return new DashboardApiException(DashboardApiException.Reason.NOT_FOUND, "no recurring job " + id);
    }

    /** Waits for a count read on another thread and rethrows what it threw. */
    private static <T> T join(Future<T> future) {
        try {
            return future.get();
        } catch (ExecutionException e) {
            switch (e.getCause()) {
                case RuntimeException runtime -> throw runtime;
                case Error error -> throw error;
                default -> throw new IllegalStateException(e.getCause());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while reading the overview", e);
        }
    }
}
