package io.github.kigsmtua.milau.storage.redis;

import static io.github.kigsmtua.milau.storage.redis.Replies.list;
import static io.github.kigsmtua.milau.storage.redis.Replies.micros;
import static io.github.kigsmtua.milau.storage.redis.Replies.number;
import static io.github.kigsmtua.milau.storage.redis.Replies.string;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobConstraints;
import io.github.kigsmtua.milau.core.job.JobFailure;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobLogLine;
import io.github.kigsmtua.milau.core.job.JobProgress;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.job.Lease;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.json.JobRecordJson;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import io.github.kigsmtua.milau.core.recurring.RecurringJob;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import io.github.kigsmtua.milau.core.storage.ClaimRequest;
import io.github.kigsmtua.milau.core.storage.JobAlreadyExistsException;
import io.github.kigsmtua.milau.core.storage.JobNotFoundException;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.JobStorageException;
import io.github.kigsmtua.milau.core.storage.JobVersionConflictException;
import io.github.kigsmtua.milau.core.storage.Page;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.core.storage.RecurringJobNotFoundException;
import io.github.kigsmtua.milau.core.storage.RecurringJobStorage;
import io.github.kigsmtua.milau.core.storage.RecurringJobVersionConflictException;
import io.github.kigsmtua.milau.core.storage.RecurringRun;
import io.github.kigsmtua.milau.core.storage.ScheduledRuns;
import io.github.kigsmtua.milau.core.storage.ServerInfo;
import io.github.kigsmtua.milau.core.storage.ServerStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import redis.clients.jedis.Connection;
import redis.clients.jedis.RedisClient;
import redis.clients.jedis.RedisClusterClient;
import redis.clients.jedis.RedisSentinelClient;
import redis.clients.jedis.UnifiedJedis;
import redis.clients.jedis.exceptions.JedisException;
import redis.clients.jedis.util.Pool;

/**
 * A {@link JobStorage} and {@link RecurringJobStorage} that keeps jobs and recurring jobs in Redis 7
 * or later.
 *
 * <pre>{@code
 * RedisClient redis = RedisClient.create("redis://localhost:6379");
 * RedisJobStorage storage = RedisJobStorage.builder(redis)
 *         .keyPrefix("milau")
 *         .build();
 * JobClient client = new JobClient(storage);
 * }</pre>
 *
 * <p>Every operation that changes more than one key is one Lua script, which Redis runs atomically.
 * A job is a hash; sorted sets index the jobs by state, by when each queue's jobs are ready, by lease
 * expiry and by when they finished. A claim is two scripts: the first takes the earliest ready jobs
 * of the queue and moves their ready time to the end of the new lease, so no other claim sees them;
 * the second writes each job as PROCESSING, guarded by its version. If the claimer dies in between,
 * the jobs are ready again when that lease would have ended. Every other write is an optimistic
 * update guarded by the job's version, so the state machine stays in {@link Job}, in Java.
 *
 * <p>Every key starts with the hash tag {@code {prefix}:}, so all of one storage's keys are in one
 * hash slot, and several storages can share a Redis database under different prefixes.
 *
 * <p>The provider uses the {@link UnifiedJedis} it is given, such as a {@code RedisClient} with its
 * connection pool, and never closes it. Jedis's blocking calls park a virtual thread rather than
 * pinning its carrier, so the provider suits virtual threads. All times, including due times and
 * lease expiry, come from the provider's {@link Clock}, not from Redis, so every node should run
 * with a synchronized clock. Thread-safe.
 *
 * <p>Redis keeps jobs only as durably as it is configured to: run it with the append-only file
 * enabled and {@code maxmemory-policy noeviction}. {@link Builder#build()} logs a warning when it
 * finds otherwise.
 *
 * <p>Give the client's connection pool a finite {@code maxWait}. With the default, which waits
 * forever, a virtual thread that wants a connection while another is being opened busy-spins in
 * Apache Commons Pool instead of parking, and enough of them occupy every carrier thread, so the
 * threads opening connections never run again. {@link Builder#build()} logs a warning when a pool
 * of a {@code RedisClient}, {@code RedisSentinelClient} or {@code RedisClusterClient} waits forever.
 */
public final class RedisJobStorage implements RecurringJobStorage {

    private static final Logger LOG = LoggerFactory.getLogger(RedisJobStorage.class);

    /**
     * The most jobs {@link #createAll} stores in one script. A larger batch is stored in steps of this
     * size and then made visible all at once.
     */
    static final int CREATE_BATCH = 500;

    /** How long a staged job of a larger batch lives if it is never published, as after a crash. */
    static final Duration STAGING_TTL = Duration.ofHours(24);

    /** How often {@link #saveRecurringJob} tries again when a concurrent save got there first. */
    private static final int SAVE_ROUNDS = 64;

    private static final Comparator<ServerStatus> SERVER_ORDER = Comparator
            .comparing(ServerStatus::firstHeartbeatAt)
            .thenComparing(ServerStatus::id);

    private final UnifiedJedis redis;
    private final RedisKeys keys;
    private final Clock clock;
    private final JobRecordJson json;
    private final JobHash jobs;
    private final RecurringJobHash recurringJobs;

    private RedisJobStorage(UnifiedJedis redis, String keyPrefix, Clock clock, JsonMapper jsonMapper) {
        this.redis = redis;
        this.keys = new RedisKeys(keyPrefix);
        this.clock = clock;
        this.json = new JobRecordJson(jsonMapper);
        this.jobs = new JobHash(json);
        this.recurringJobs = new RecurringJobHash(json);
    }

    /**
     * Starts configuring a provider.
     *
     * @param redis the client to talk to Redis through, such as a {@code RedisClient}; the provider
     *     never closes it
     * @return a builder with the defaults: key prefix {@code milau}, the system clock and the Jackson
     *     JSON mapper
     */
    public static Builder builder(UnifiedJedis redis) {
        return new Builder(redis);
    }

    /**
     * Returns the key prefix: every key of this storage starts with {@code {prefix}:}.
     *
     * @return the prefix, without braces
     */
    public String keyPrefix() {
        return keys.name();
    }

    // ---------------------------------------------------------------- jobs

    @Override
    public Job create(Job job) {
        Job stored = requireNew(job).withVersion(1);
        call("create job " + job.id(), () -> {
            createBatch(List.of(stored), false);
            return null;
        });
        return stored;
    }

    @Override
    public List<Job> createAll(List<Job> newJobs) {
        Objects.requireNonNull(newJobs, "jobs");
        var ids = new HashSet<JobId>();
        var stored = new ArrayList<Job>(newJobs.size());
        for (Job job : newJobs) {
            if (!ids.add(requireNew(job).id())) {
                throw new IllegalArgumentException("job " + job.id() + " appears twice in one batch");
            }
            stored.add(job.withVersion(1));
        }
        if (stored.isEmpty()) {
            return List.of();
        }
        return call("create " + stored.size() + " jobs", () -> {
            if (stored.size() <= CREATE_BATCH) {
                createBatch(stored, false);
            } else {
                createStaged(stored);
            }
            return List.copyOf(stored);
        });
    }

    /**
     * Stores a larger batch in two steps. First every job is stored staged, {@value #CREATE_BATCH} at
     * a time: staged jobs are invisible to claims and queries, and a taken id fails the step. Then one
     * script publishes them all at once. A batch that fails is removed again, so nothing of it is
     * ever seen; if even that fails, its staged jobs expire after {@link #STAGING_TTL}.
     */
    private void createStaged(List<Job> stored) {
        var staged = new ArrayList<String>(stored.size());
        try {
            for (int from = 0; from < stored.size(); from += CREATE_BATCH) {
                List<Job> batch = stored.subList(from, Math.min(from + CREATE_BATCH, stored.size()));
                createBatch(batch, true);
                batch.forEach(job -> staged.add(job.id().toString()));
            }
            var args = new ArrayList<String>(staged.size() + 1);
            args.add(keys.prefix());
            args.addAll(staged);
            List<?> reply = list(Scripts.PUBLISH.run(redis, List.of(keys.job(stored.getFirst().id())), args));
            if (!"ok".equals(string(reply, 0))) {
                throw new JobStorageException("staged job " + string(reply, 1) + " expired before the batch it "
                        + "belongs to was published; nothing of the batch is stored");
            }
        } catch (RuntimeException e) {
            unstage(staged, e);
            throw e;
        }
    }

    /** Removes what a failed batch staged; publishing went wrong or never happened. */
    private void unstage(List<String> staged, RuntimeException failure) {
        try {
            for (int from = 0; from < staged.size(); from += PageRequest.MAX_LIMIT) {
                var args = new ArrayList<String>();
                args.add(keys.prefix());
                args.addAll(staged.subList(from, Math.min(from + PageRequest.MAX_LIMIT, staged.size())));
                Scripts.UNSTAGE.run(redis, List.of(keys.prefix() + "job:" + args.get(1)), args);
            }
        } catch (RuntimeException e) {
            failure.addSuppressed(e);
        }
    }

    /** Stores jobs in one script: all of them, or none if an id is taken. */
    private void createBatch(List<Job> batch, boolean staged) {
        var args = new ArrayList<String>(4 + batch.size() * JobHash.NEW_JOB_ARGS);
        args.add(keys.prefix());
        args.add(staged ? "staged" : "live");
        args.add(Long.toString(STAGING_TTL.toMillis()));
        args.add(Integer.toString(batch.size()));
        for (Job job : batch) {
            jobs.addNewJob(args, job);
        }
        List<?> reply = list(Scripts.CREATE.run(redis, List.of(keys.job(batch.getFirst().id())), args));
        if ("exists".equals(string(reply, 0))) {
            throw new JobAlreadyExistsException(JobId.parse(string(reply, 1)));
        }
    }

    private static Job requireNew(Job job) {
        Objects.requireNonNull(job, "job");
        if (job.version() != 0 || job.history().size() != 1) {
            throw new IllegalArgumentException("job " + job.id() + " is not new: version " + job.version()
                    + ", " + job.history().size() + " state changes");
        }
        return job;
    }

    @Override
    public List<Job> claim(ClaimRequest request) {
        Objects.requireNonNull(request, "request");
        Instant now = now();
        Instant leaseEnd = new Lease(request.owner(), now.plus(request.leaseDuration())).expiresAt();
        return call("claim jobs from queue " + request.queue(), () -> {
            List<?> reserved = list(Scripts.RESERVE.run(redis, List.of(keys.ready(request.queue())),
                    List.of(keys.prefix(), micros(now), Integer.toString(request.limit()), micros(leaseEnd))));
            var candidates = new ArrayList<Job>(reserved.size());
            for (Object row : reserved) {
                claimed(list(row), now, request).ifPresent(candidates::add);
            }
            if (candidates.isEmpty()) {
                return List.of();
            }
            List<String> outcomes = writeAll(candidates);
            var claimed = new ArrayList<Job>(candidates.size());
            for (int i = 0; i < candidates.size(); i++) {
                // Anything but ok means another writer, such as a delete, changed the job after it was
                // reserved; that write stands and the job is not claimed.
                if ("ok".equals(outcomes.get(i))) {
                    claimed.add(candidates.get(i));
                }
            }
            return List.copyOf(claimed);
        });
    }

    /** The job a reserved hash becomes once claimed, or empty if it cannot be claimed after all. */
    private Optional<Job> claimed(List<?> row, Instant now, ClaimRequest request) {
        try {
            return jobs.read(row).map(candidate -> candidate
                    .claim(now, request.owner(), request.leaseDuration())
                    .withVersion(candidate.version() + 1));
        } catch (JobStorageException | IllegalStateException e) {
            // One unreadable job must not stop its queue. It stays reserved until the lease would
            // have ended, and is tried again then.
            LOG.warn("Skipping job {} in queue {}: it cannot be claimed", string(row, 0), request.queue(), e);
            return Optional.empty();
        }
    }

    @Override
    public Job renewLease(Job job, Duration leaseDuration) {
        Objects.requireNonNull(leaseDuration, "leaseDuration");
        if (leaseDuration.isNegative() || leaseDuration.isZero()) {
            throw new IllegalArgumentException("leaseDuration must be positive: " + leaseDuration);
        }
        return write(job, stored -> stored.renewLease(now().plus(leaseDuration)));
    }

    @Override
    public Job complete(Job job) {
        return write(job, stored -> stored.succeed(now()));
    }

    @Override
    public Job fail(Job job, JobFailure failure) {
        Objects.requireNonNull(failure, "failure");
        return write(job, stored -> stored.fail(now(), failure));
    }

    @Override
    public Job reschedule(Job job, Instant scheduledAt, String reason) {
        Objects.requireNonNull(scheduledAt, "scheduledAt");
        Objects.requireNonNull(reason, "reason");
        return write(job, stored -> stored.schedule(now(), scheduledAt, reason));
    }

    @Override
    public Job enqueue(Job job, String reason) {
        Objects.requireNonNull(reason, "reason");
        return write(job, stored -> stored.enqueue(now(), reason));
    }

    @Override
    public Job release(Job job, String reason) {
        Objects.requireNonNull(reason, "reason");
        return write(job, stored -> stored.release(now(), reason));
    }

    @Override
    public Job delete(Job job, String reason) {
        Objects.requireNonNull(reason, "reason");
        return write(job, stored -> stored.delete(now(), reason));
    }

    /**
     * Applies {@code change} to the stored job if it is still at the version of {@code job}, and
     * stores the result at the next version. The script repeats the version check, so a writer that
     * raced this one between the read and the write is detected rather than overwritten.
     */
    private Job write(Job job, UnaryOperator<Job> change) {
        Objects.requireNonNull(job, "job");
        Job stored = find(job.id()).orElseThrow(() -> new JobNotFoundException(job.id()));
        if (stored.version() != job.version()) {
            throw new JobVersionConflictException(job.id(), job.version(), stored.version());
        }
        Job next = change.apply(stored).withVersion(stored.version() + 1);
        String outcome = call("write job " + job.id(), () -> writeAll(List.of(next)).getFirst());
        if (outcome.equals("ok")) {
            return next;
        }
        if (outcome.equals("missing")) {
            throw new JobNotFoundException(job.id());
        }
        long actual = Long.parseLong(outcome.substring(outcome.indexOf(':') + 1));
        throw new JobVersionConflictException(job.id(), job.version(), actual);
    }

    /** Writes each job over the version before its own, and returns each write's outcome. */
    private List<String> writeAll(List<Job> next) {
        var args = new ArrayList<String>(2 + next.size() * JobHash.WRITE_ARGS);
        args.add(keys.prefix());
        args.add(Integer.toString(next.size()));
        for (Job job : next) {
            jobs.addWrite(args, job, job.version() - 1);
        }
        List<?> reply = list(Scripts.WRITE.run(redis, List.of(keys.job(next.getFirst().id())), args));
        var outcomes = new ArrayList<String>(reply.size());
        for (int i = 0; i < reply.size(); i++) {
            outcomes.add(string(reply, i));
        }
        return outcomes;
    }

    @Override
    public Optional<Job> find(JobId id) {
        Objects.requireNonNull(id, "id");
        return call("find job " + id, () -> {
            var row = new ArrayList<Object>(JobHash.FIELDS.length + 1);
            row.add(id.toString());
            row.addAll(redis.hmget(keys.job(id), JobHash.FIELDS));
            return jobs.read(row);
        });
    }

    @Override
    public Page<Job> findByState(JobState state, PageRequest page) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(page, "page");
        return call("find " + state + " jobs", () -> {
            List<?> reply = list(Scripts.PAGE.run(redis, List.of(keys.state(state)),
                    List.of(keys.prefix(), Integer.toString(page.offset()), Integer.toString(page.limit()))));
            return new Page<>(readJobs(reply.get(1)), number(reply.getFirst()), page);
        });
    }

    @Override
    public List<Job> findExpiredLeases(int limit) {
        requireLimit(limit);
        Instant now = now();
        return call("find expired leases", () -> readJobs(Scripts.EXPIRED.run(redis, List.of(keys.leases()),
                List.of(keys.prefix(), micros(now), Integer.toString(limit)))));
    }

    private List<Job> readJobs(Object rows) {
        var found = new ArrayList<Job>();
        for (Object row : list(rows)) {
            jobs.read(list(row)).ifPresent(found::add);
        }
        return List.copyOf(found);
    }

    @Override
    public int purge(JobState state, Duration olderThan, int limit) {
        Objects.requireNonNull(state, "state");
        if (state != JobState.SUCCEEDED && state != JobState.FAILED && state != JobState.DELETED) {
            throw new IllegalArgumentException("only SUCCEEDED, FAILED and DELETED jobs can be purged, not " + state);
        }
        Objects.requireNonNull(olderThan, "olderThan");
        if (olderThan.isNegative()) {
            throw new IllegalArgumentException("olderThan must not be negative: " + olderThan);
        }
        requireLimit(limit);
        Instant cutoff = now().minus(olderThan);
        return call("purge " + state + " jobs", () -> Math.toIntExact(number(Scripts.PURGE.run(redis,
                List.of(keys.ended(state)), List.of(keys.prefix(), micros(cutoff), Integer.toString(limit))))));
    }

    // ---------------------------------------------------------------- logs and progress

    @Override
    public void appendLog(JobId id, List<JobLogLine> lines) {
        Objects.requireNonNull(id, "id");
        if (lines.size() > JobConstraints.MAX_LOG_LINES) {
            throw new IllegalArgumentException("at most " + JobConstraints.MAX_LOG_LINES
                    + " log lines can be added at once, got " + lines.size());
        }
        if (lines.isEmpty()) {
            return;
        }
        var args = new ArrayList<String>(3 + lines.size());
        args.add(keys.prefix());
        args.add(id.toString());
        args.add(Integer.toString(JobConstraints.MAX_LOG_LINES));
        lines.forEach(line -> args.add(json.writeLogLine(line)));
        requireFound(id, call("add to the log of job " + id,
                () -> number(Scripts.APPEND_LOG.run(redis, List.of(keys.jobLog(id)), args))));
    }

    @Override
    public List<JobLogLine> findLog(JobId id, long afterSequence, int limit) {
        Objects.requireNonNull(id, "id");
        requireLimit(limit);
        return call("read the log of job " + id, () -> {
            List<?> reply = list(Scripts.READ_LOG.run(redis, List.of(keys.jobLog(id)), List.of(
                    keys.prefix(), id.toString(), Long.toString(afterSequence), Integer.toString(limit))));
            long first = number(reply.getFirst());
            var lines = new ArrayList<JobLogLine>(reply.size() - 1);
            for (int i = 1; i < reply.size(); i++) {
                try {
                    lines.add(json.readLogLine(first + i - 1, string(reply, i)));
                } catch (RuntimeException e) {
                    throw new JobStorageException("the log of job " + id + " is stored in a form this version of "
                            + "Milau cannot read", e);
                }
            }
            return List.copyOf(lines);
        });
    }

    @Override
    public void saveProgress(JobId id, JobProgress progress) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(progress, "progress");
        requireFound(id, call("store the progress of job " + id,
                () -> number(Scripts.SAVE_PROGRESS.run(redis, List.of(keys.job(id)), List.of(
                        keys.prefix(), Integer.toString(progress.attempt()), Long.toString(progress.done()),
                        Long.toString(progress.total()), micros(progress.at()))))));
    }

    @Override
    public Optional<JobProgress> findProgress(JobId id) {
        Objects.requireNonNull(id, "id");
        return call("read the progress of job " + id, () -> {
            List<String> fields = redis.hmget(
                    keys.job(id), "progress_attempt", "progress_done", "progress_total", "progress_at");
            return fields.getFirst() == null
                    ? Optional.empty()
                    : Optional.of(new JobProgress(Integer.parseInt(fields.get(0)), Long.parseLong(fields.get(1)),
                            Long.parseLong(fields.get(2)), Replies.instant(fields.get(3))));
        });
    }

    private static void requireFound(JobId id, long found) {
        if (found == 0) {
            throw new JobNotFoundException(id);
        }
    }

    // ---------------------------------------------------------------- background job servers

    @Override
    public ServerStatus heartbeat(ServerInfo server) {
        Objects.requireNonNull(server, "server");
        Instant now = now();
        return call("record the heartbeat of server " + server.id(), () -> {
            List<?> reply = list(Scripts.HEARTBEAT.run(redis, List.of(keys.server(server.id())), List.of(
                    keys.prefix(), server.id(), server.name(), json.writeStrings(server.queues()),
                    Integer.toString(server.workerCount()), micros(now))));
            return new ServerStatus(server, Replies.instant(string(reply, 0)), Replies.instant(string(reply, 1)));
        });
    }

    @Override
    public List<ServerStatus> findServers() {
        return call("find servers", () -> {
            var servers = new ArrayList<ServerStatus>();
            for (Object item : list(Scripts.SERVERS.run(redis, List.of(keys.servers()), List.of(keys.prefix())))) {
                List<?> row = list(item);
                String id = string(row, 0);
                if (string(row, 1) == null) {
                    continue; // forgotten between the two reads of the script; cannot happen, but harmless
                }
                try {
                    var info = new ServerInfo(id, string(row, 1), json.readStrings(string(row, 2)),
                            Integer.parseInt(string(row, 3)));
                    servers.add(new ServerStatus(info, Replies.instant(string(row, 4)),
                            Replies.instant(string(row, 5))));
                } catch (RuntimeException e) {
                    throw new JobStorageException("server " + id + " is stored in a form this version of Milau "
                            + "cannot read", e);
                }
            }
            servers.sort(SERVER_ORDER);
            return List.copyOf(servers);
        });
    }

    @Override
    public boolean removeServer(String serverId) {
        Objects.requireNonNull(serverId, "serverId");
        return call("remove server " + serverId, () -> number(Scripts.REMOVE_SERVER.run(redis,
                List.of(keys.server(serverId)), List.of(keys.prefix(), serverId))) > 0);
    }

    @Override
    public int removeServersSilentFor(Duration timeout) {
        requirePositive(timeout, "timeout");
        Instant cutoff = now().minus(timeout);
        return call("remove silent servers", () -> Math.toIntExact(number(Scripts.REMOVE_SILENT.run(redis,
                List.of(keys.servers()), List.of(keys.prefix(), micros(cutoff))))));
    }

    @Override
    public boolean acquireMaster(String serverId, Duration leaseDuration) {
        Objects.requireNonNull(serverId, "serverId");
        requirePositive(leaseDuration, "leaseDuration");
        Instant now = now();
        return call("acquire the master lease for " + serverId, () -> number(Scripts.ACQUIRE_MASTER.run(redis,
                List.of(keys.master()),
                List.of(keys.prefix(), serverId, micros(now), micros(now.plus(leaseDuration))))) == 1);
    }

    @Override
    public void releaseMaster(String serverId) {
        Objects.requireNonNull(serverId, "serverId");
        call("release the master lease of " + serverId,
                () -> Scripts.RELEASE_MASTER.run(redis, List.of(keys.master()), List.of(keys.prefix(), serverId)));
    }

    // ---------------------------------------------------------------- recurring jobs

    @Override
    public RecurringJob saveRecurringJob(RecurringJobDefinition definition) {
        Objects.requireNonNull(definition, "definition");
        Instant now = now();
        return call("save recurring job " + definition.id(), () -> {
            // A save that loses to a concurrent one reads again and works out its change anew.
            for (int round = 0; round < SAVE_ROUNDS; round++) {
                Optional<RecurringJob> stored = readRecurringJob(definition.id());
                RecurringJob next;
                if (stored.isPresent()) {
                    RecurringJob current = stored.get();
                    RecurringJob updated = current.update(definition, now);
                    if (updated == current) {
                        return current;
                    }
                    next = updated.withVersion(current.version() + 1);
                } else {
                    next = RecurringJob.create(definition, now).withVersion(1);
                }
                var args = new ArrayList<String>(4 + RecurringJobHash.FIELDS.length);
                args.add(keys.prefix());
                args.add(definition.id());
                args.add(stored.map(current -> Long.toString(current.version())).orElse(""));
                recurringJobs.addFields(args, next);
                args.add(micros(next.nextRunAt()));
                Object reply = Scripts.SAVE_RECURRING.run(redis, List.of(keys.recurringJob(definition.id())), args);
                if ("ok".equals(reply)) {
                    return next;
                }
            }
            throw new JobStorageException("recurring job " + definition.id() + " kept changing while it was "
                    + "being saved; save it again");
        });
    }

    @Override
    public Optional<RecurringJob> findRecurringJob(String id) {
        Objects.requireNonNull(id, "id");
        return call("find recurring job " + id, () -> readRecurringJob(id));
    }

    private Optional<RecurringJob> readRecurringJob(String id) {
        var row = new ArrayList<Object>(RecurringJobHash.FIELDS.length + 1);
        row.add(id);
        row.addAll(redis.hmget(keys.recurringJob(id), RecurringJobHash.FIELDS));
        return recurringJobs.read(row);
    }

    @Override
    public Page<RecurringJob> findRecurringJobs(PageRequest page) {
        Objects.requireNonNull(page, "page");
        return call("find recurring jobs", () -> {
            List<?> reply = list(Scripts.RECURRING_PAGE.run(redis, List.of(keys.recurringJobs()),
                    List.of(keys.prefix(), Integer.toString(page.offset()), Integer.toString(page.limit()))));
            var items = new ArrayList<RecurringJob>();
            for (Object row : list(reply.get(1))) {
                recurringJobs.read(list(row)).ifPresent(items::add);
            }
            return new Page<>(items, number(reply.getFirst()), page);
        });
    }

    /**
     * {@inheritDoc}
     *
     * <p>A recurring job that cannot be read is logged and skipped, and the read carries on past it,
     * so fewer than {@code limit} recurring jobs means no more are due.
     */
    @Override
    public List<RecurringJob> findDueRecurringJobs(Instant dueBy, int limit) {
        Objects.requireNonNull(dueBy, "dueBy");
        requireLimit(limit);
        return call("find due recurring jobs", () -> {
            var due = new ArrayList<RecurringJob>();
            int offset = 0;
            while (due.size() < limit) {
                int wanted = limit - due.size();
                List<?> rows = list(Scripts.RECURRING_DUE.run(redis, List.of(keys.recurringDue()), List.of(
                        keys.prefix(), micros(dueBy), Integer.toString(offset), Integer.toString(wanted))));
                for (Object item : rows) {
                    List<?> row = list(item);
                    try {
                        recurringJobs.read(row).ifPresent(due::add);
                    } catch (JobStorageException e) {
                        LOG.warn("Skipping due recurring job {}: it cannot be read", string(row, 0), e);
                    }
                }
                if (rows.size() < wanted) {
                    break;
                }
                offset += rows.size();
            }
            return List.copyOf(due);
        });
    }

    @Override
    public ScheduledRuns scheduleRecurringRuns(RecurringJob recurringJob, List<RecurringRun> runs, Instant nextRunAt) {
        Objects.requireNonNull(recurringJob, "recurringJob");
        Objects.requireNonNull(nextRunAt, "nextRunAt");
        var slots = new HashSet<String>();
        for (RecurringRun run : Objects.requireNonNull(runs, "runs")) {
            if (!slots.add(micros(run.slot()))) {
                throw new IllegalArgumentException("two runs of recurring job " + recurringJob.id()
                        + " are for slot " + run.slot());
            }
        }
        String id = recurringJob.id();
        Instant next = nextRunAt.truncatedTo(ChronoUnit.MICROS);
        var args = new ArrayList<String>(7 + runs.size() * (1 + JobHash.NEW_JOB_ARGS));
        args.add(keys.prefix());
        args.add(id);
        args.add(Long.toString(recurringJob.version()));
        args.add(Long.toString(recurringJob.version() + 1));
        args.add(next.toString());
        args.add(micros(next));
        args.add(Integer.toString(runs.size()));
        for (RecurringRun run : runs) {
            args.add(micros(run.slot()));
            jobs.addNewJob(args, run.job());
        }
        return call("schedule recurring job " + id, () -> {
            List<?> reply = list(Scripts.SCHEDULE_RUNS.run(redis, List.of(keys.recurringJob(id)), args));
            switch (string(reply, 0)) {
                case "ok" -> {
                    var created = new ArrayList<Job>();
                    for (Object index : list(reply.get(1))) {
                        created.add(runs.get(Math.toIntExact(number(index))).job().withVersion(1));
                    }
                    RecurringJob stored = recurringJobs.read(list(reply.get(2)))
                            .orElseThrow(() -> new JobStorageException("recurring job " + id + " vanished while "
                                    + "its runs were scheduled"));
                    return new ScheduledRuns(stored, created);
                }
                case "missing" -> throw new RecurringJobNotFoundException(id);
                case "conflict" -> throw new RecurringJobVersionConflictException(
                        id, recurringJob.version(), Long.parseLong(string(reply, 1)));
                case "exists" -> throw new JobAlreadyExistsException(JobId.parse(string(reply, 1)));
                default -> throw new JobStorageException("Redis replied " + reply + " to scheduling recurring job "
                        + id);
            }
        });
    }

    @Override
    public boolean deleteRecurringJob(String id) {
        Objects.requireNonNull(id, "id");
        return call("delete recurring job " + id, () -> number(Scripts.DELETE_RECURRING.run(redis,
                List.of(keys.recurringJob(id)), List.of(keys.prefix(), id))) > 0);
    }

    // ---------------------------------------------------------------- helpers

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    /** Runs {@code work}, turning a failure to talk to Redis into a {@link JobStorageException}. */
    private static <T> T call(String action, Supplier<T> work) {
        try {
            return work.get();
        } catch (JedisException e) {
            throw new JobStorageException("cannot " + action, e);
        }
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

    /** Configures a {@link RedisJobStorage}. */
    public static final class Builder {

        private final UnifiedJedis redis;
        private String keyPrefix = "milau";
        private Clock clock = Clock.systemUTC();
        private JsonMapper jsonMapper;

        private Builder(UnifiedJedis redis) {
            this.redis = Objects.requireNonNull(redis, "redis");
        }

        /**
         * Sets the key prefix: every key starts with {@code {prefix}:}. Storages with different
         * prefixes share a Redis database without seeing each other's jobs. Default {@code milau}.
         *
         * @param keyPrefix 1 to 64 letters, digits, {@code .}, {@code _}, {@code :} or {@code -}
         * @return this builder
         * @throws IllegalArgumentException if the prefix holds anything else
         */
        public Builder keyPrefix(String keyPrefix) {
            this.keyPrefix = RedisKeys.requireName(keyPrefix);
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
         * Sets the JSON mapper that writes and reads the stored history, labels and metadata. Default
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
         * Checks that Redis answers, logs a warning if its configuration puts jobs at risk or the
         * client's connection pool waits forever for a connection, and creates the provider.
         *
         * @return the provider
         * @throws JobStorageException if Redis cannot be reached
         */
        public RedisJobStorage build() {
            try {
                redis.ping();
            } catch (JedisException e) {
                throw new JobStorageException("cannot connect to Redis", e);
            }
            durabilityRisks(redis).forEach(LOG::warn);
            unboundedPoolWait(redis).ifPresent(LOG::warn);
            return new RedisJobStorage(
                    redis, keyPrefix, clock, jsonMapper == null ? new JacksonJsonMapper() : jsonMapper);
        }

        /**
         * Lists what in Redis's configuration can lose jobs: the append-only file off, or an eviction
         * policy. Hosted Redis services that hide {@code INFO} are not checked.
         */
        static List<String> durabilityRisks(UnifiedJedis redis) {
            String info;
            try {
                info = redis.info("persistence") + "\n" + redis.info("memory");
            } catch (JedisException e) {
                LOG.debug("Cannot read INFO to check how durably Redis keeps jobs", e);
                return List.of();
            }
            var risks = new ArrayList<String>();
            if (!infoField(info, "aof_enabled").equals("1")) {
                risks.add("Redis runs without the append-only file (appendonly no): jobs written since the last "
                        + "snapshot are lost if Redis stops. Run Redis with appendonly yes.");
            }
            String policy = infoField(info, "maxmemory_policy");
            if (!policy.isEmpty() && !policy.equals("noeviction")) {
                risks.add("Redis may evict keys (maxmemory-policy " + policy + "): an evicted job is lost. Run "
                        + "Redis with maxmemory-policy noeviction.");
            }
            return risks;
        }

        /**
         * Warns of a {@code RedisClient}, {@code RedisSentinelClient} or {@code RedisClusterClient}
         * with a pool that waits forever for a connection (a negative {@code maxWait}, the default):
         * its waiting threads busy-spin rather than park, which can starve every virtual-thread
         * carrier. A client built on a custom connection provider is not checked.
         */
        static Optional<String> unboundedPoolWait(UnifiedJedis redis) {
            Collection<? extends Pool<Connection>> pools;
            try {
                pools = switch (redis) {
                    case RedisClient client -> List.of(client.getPool());
                    case RedisSentinelClient client -> client.getPrimaryNodesConnectionMap().values();
                    case RedisClusterClient client -> client.getClusterNodes().values();
                    default -> List.of();
                };
            } catch (ClassCastException e) {
                LOG.debug("Cannot see the pools of a Redis client with a custom connection provider", e);
                return Optional.empty();
            }
            if (pools.stream().anyMatch(pool -> pool.getMaxWaitDuration().isNegative())) {
                return Optional.of("A connection pool of the Redis client waits forever for a connection (maxWait "
                        + "unset): Apache Commons Pool then busy-spins a waiting thread instead of parking it, "
                        + "and on virtual threads the spinners can take every carrier thread so no connection "
                        + "is ever opened. Give the pool a finite maxWait, as with ConnectionPoolConfig"
                        + ".setMaxWait(Duration.ofSeconds(5)).");
            }
            return Optional.empty();
        }

        private static String infoField(String info, String name) {
            return Arrays.stream(info.split("\r?\n"))
                    .filter(line -> line.startsWith(name + ":"))
                    .map(line -> line.substring(name.length() + 1).strip())
                    .findFirst()
                    .orElse("");
        }
    }
}
