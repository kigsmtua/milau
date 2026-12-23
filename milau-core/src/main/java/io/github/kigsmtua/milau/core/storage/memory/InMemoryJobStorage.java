package io.github.kigsmtua.milau.core.storage.memory;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobConstraints;
import io.github.kigsmtua.milau.core.job.JobFailure;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobLogLine;
import io.github.kigsmtua.milau.core.job.JobProgress;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.recurring.RecurringJob;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import io.github.kigsmtua.milau.core.storage.ClaimRequest;
import io.github.kigsmtua.milau.core.storage.JobAlreadyExistsException;
import io.github.kigsmtua.milau.core.storage.JobNotFoundException;
import io.github.kigsmtua.milau.core.storage.JobStorage;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

/**
 * A {@link JobStorage} and {@link RecurringJobStorage} that keeps jobs and recurring jobs in memory,
 * for tests and local development. Nothing survives the JVM.
 *
 * <p>It takes no locks, so it never blocks a virtual thread's carrier. Each job is one entry in a
 * {@link ConcurrentHashMap} holding an immutable {@link Job}; every write is an atomic
 * compare-and-set on that entry, guarded by the job's version. A claim scans for claimable jobs and
 * takes each with a compare-and-set, skipping any job another claimer took first, which is the
 * in-memory equivalent of {@code SELECT ... FOR UPDATE SKIP LOCKED}. A claim scans every job, so it
 * suits the job counts of tests and development, not production.
 *
 * <p>Recurring jobs are entries of another map, written with the same compare-and-set. The runs of
 * a recurring job are indexed by recurring job id and slot, which keeps one run per slot.
 * {@link #createAll} checks every id before it stores any job, so a batch with a taken id stores
 * nothing; a batch racing a concurrent {@link #create} of one of its ids can be seen half stored
 * until it is taken back.
 */
public final class InMemoryJobStorage implements RecurringJobStorage {

    private static final Comparator<Job> READY_ORDER = Comparator
            .comparing((Job job) -> job.readyAt().orElseThrow())
            .thenComparing(Job::id);

    private static final Comparator<Job> EXPIRY_ORDER = Comparator
            .comparing((Job job) -> job.lease().expiresAt())
            .thenComparing(Job::id);

    private static final Comparator<ServerStatus> SERVER_ORDER = Comparator
            .comparing(ServerStatus::firstHeartbeatAt)
            .thenComparing(ServerStatus::id);

    private final ConcurrentHashMap<JobId, Job> jobs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<JobId, Output> outputs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ServerStatus> servers = new ConcurrentHashMap<>();
    private final AtomicReference<MasterLease> master = new AtomicReference<>();
    private final ConcurrentHashMap<String, RecurringJob> recurringJobs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<RunKey, JobId> runs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<JobId, RunKey> runsByJob = new ConcurrentHashMap<>();
    private final Clock clock;

    /** The master lease: who holds it and until when. */
    private record MasterLease(String owner, Instant expiresAt) {
    }

    /** What a job has written: its latest log lines, the number of the last one, and its progress. */
    private record Output(long lastSequence, List<JobLogLine> lines, JobProgress progress) {

        static final Output EMPTY = new Output(0, List.of(), null);

        Output append(List<JobLogLine> newLines) {
            var all = new ArrayList<JobLogLine>(lines.size() + newLines.size());
            all.addAll(lines);
            long sequence = lastSequence;
            for (JobLogLine line : newLines) {
                all.add(line.withSequence(++sequence));
            }
            int dropped = Math.max(0, all.size() - JobConstraints.MAX_LOG_LINES);
            return new Output(sequence, List.copyOf(all.subList(dropped, all.size())), progress);
        }

        Output report(JobProgress newProgress) {
            return progress != null && progress.attempt() > newProgress.attempt()
                    ? this
                    : new Output(lastSequence, lines, newProgress);
        }
    }

    /** The slot of a recurring job that a run was made for. */
    private record RunKey(String recurringJobId, Instant slot) {
    }

    /** Creates an empty storage on the system clock. */
    public InMemoryJobStorage() {
        this(Clock.systemUTC());
    }

    /**
     * Creates an empty storage.
     *
     * @param clock the clock that judges due times and lease expiry
     */
    public InMemoryJobStorage(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Job create(Job job) {
        requireNew(job);
        Job stored = job.withVersion(1);
        if (jobs.putIfAbsent(job.id(), stored) != null) {
            throw new JobAlreadyExistsException(job.id());
        }
        return stored;
    }

    @Override
    public List<Job> createAll(List<Job> newJobs) {
        Objects.requireNonNull(newJobs, "jobs");
        var ids = new HashSet<JobId>();
        var stored = new ArrayList<Job>(newJobs.size());
        for (Job job : newJobs) {
            requireNew(job);
            if (!ids.add(job.id())) {
                throw new IllegalArgumentException("job " + job.id() + " appears twice in one batch");
            }
            stored.add(job.withVersion(1));
        }
        for (Job job : stored) {
            if (jobs.containsKey(job.id())) {
                throw new JobAlreadyExistsException(job.id());
            }
        }
        var inserted = new ArrayList<Job>(stored.size());
        for (Job job : stored) {
            if (jobs.putIfAbsent(job.id(), job) != null) {
                // Lost a race with a concurrent create: take back what this batch stored.
                inserted.forEach(done -> jobs.remove(done.id(), done));
                throw new JobAlreadyExistsException(job.id());
            }
            inserted.add(job);
        }
        return List.copyOf(stored);
    }

    private static void requireNew(Job job) {
        Objects.requireNonNull(job, "job");
        if (job.version() != 0 || job.history().size() != 1) {
            throw new IllegalArgumentException(
                    "job " + job.id() + " is not new: version " + job.version()
                            + ", " + job.history().size() + " state changes");
        }
    }

    @Override
    public List<Job> claim(ClaimRequest request) {
        Objects.requireNonNull(request, "request");
        Instant now = clock.instant();
        List<Job> candidates = jobs.values().stream()
                .filter(job -> job.queue().equals(request.queue()) && job.isClaimableAt(now))
                .sorted(READY_ORDER)
                .toList();
        var claimed = new ArrayList<Job>(Math.min(request.limit(), candidates.size()));
        for (Job candidate : candidates) {
            if (claimed.size() == request.limit()) {
                break;
            }
            Job next = candidate
                    .claim(now, request.owner(), request.leaseDuration())
                    .withVersion(candidate.version() + 1);
            // Succeeds only if nobody wrote the job since the scan; otherwise skip it.
            if (jobs.replace(candidate.id(), candidate, next)) {
                claimed.add(next);
            }
        }
        return List.copyOf(claimed);
    }

    @Override
    public Job renewLease(Job job, Duration leaseDuration) {
        Objects.requireNonNull(leaseDuration, "leaseDuration");
        if (leaseDuration.isNegative() || leaseDuration.isZero()) {
            throw new IllegalArgumentException("leaseDuration must be positive: " + leaseDuration);
        }
        return write(job, stored -> stored.renewLease(clock.instant().plus(leaseDuration)));
    }

    @Override
    public Job complete(Job job) {
        return write(job, stored -> stored.succeed(clock.instant()));
    }

    @Override
    public Job fail(Job job, JobFailure failure) {
        Objects.requireNonNull(failure, "failure");
        return write(job, stored -> stored.fail(clock.instant(), failure));
    }

    @Override
    public Job reschedule(Job job, Instant scheduledAt, String reason) {
        Objects.requireNonNull(scheduledAt, "scheduledAt");
        Objects.requireNonNull(reason, "reason");
        return write(job, stored -> stored.schedule(clock.instant(), scheduledAt, reason));
    }

    @Override
    public Job enqueue(Job job, String reason) {
        Objects.requireNonNull(reason, "reason");
        return write(job, stored -> stored.enqueue(clock.instant(), reason));
    }

    @Override
    public Job release(Job job, String reason) {
        Objects.requireNonNull(reason, "reason");
        return write(job, stored -> stored.release(clock.instant(), reason));
    }

    @Override
    public Job delete(Job job, String reason) {
        Objects.requireNonNull(reason, "reason");
        return write(job, stored -> stored.delete(clock.instant(), reason));
    }

    @Override
    public Optional<Job> find(JobId id) {
        return Optional.ofNullable(jobs.get(Objects.requireNonNull(id, "id")));
    }

    @Override
    public Page<Job> findByState(JobState state, PageRequest page) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(page, "page");
        List<Job> matching = jobs.values().stream()
                .filter(job -> job.state() == state)
                .sorted(Comparator.comparing(Job::id))
                .toList();
        List<Job> items = matching.stream().skip(page.offset()).limit(page.limit()).toList();
        return new Page<>(items, matching.size(), page);
    }

    @Override
    public List<Job> findExpiredLeases(int limit) {
        requireLimit(limit);
        Instant now = clock.instant();
        return jobs.values().stream()
                .filter(job -> job.lease() != null && job.lease().isExpiredAt(now))
                .sorted(EXPIRY_ORDER)
                .limit(limit)
                .toList();
    }

    @Override
    public int purge(JobState state, Duration olderThan, int limit) {
        requirePurgeable(state);
        Objects.requireNonNull(olderThan, "olderThan");
        if (olderThan.isNegative()) {
            throw new IllegalArgumentException("olderThan must not be negative: " + olderThan);
        }
        requireLimit(limit);
        Instant cutoff = clock.instant().minus(olderThan);
        List<Job> expired = jobs.values().stream()
                .filter(job -> job.state() == state && !job.updatedAt().isAfter(cutoff))
                .sorted(Comparator.comparing(Job::updatedAt).thenComparing(Job::id))
                .limit(limit)
                .toList();
        int removed = 0;
        for (Job job : expired) {
            // Removes the job only if nobody wrote it since the scan.
            if (jobs.remove(job.id(), job)) {
                outputs.remove(job.id());
                RunKey run = runsByJob.remove(job.id());
                if (run != null) {
                    runs.remove(run, job.id());
                }
                removed++;
            }
        }
        return removed;
    }

    @Override
    public void appendLog(JobId id, List<JobLogLine> lines) {
        List<JobLogLine> added = List.copyOf(lines);
        if (added.size() > JobConstraints.MAX_LOG_LINES) {
            throw new IllegalArgumentException("at most " + JobConstraints.MAX_LOG_LINES
                    + " log lines can be added at once, got " + added.size());
        }
        writeOutput(id, output -> output.append(added));
    }

    @Override
    public List<JobLogLine> findLog(JobId id, long afterSequence, int limit) {
        Objects.requireNonNull(id, "id");
        requireLimit(limit);
        return outputs.getOrDefault(id, Output.EMPTY).lines().stream()
                .filter(line -> line.sequence() > afterSequence)
                .limit(limit)
                .toList();
    }

    @Override
    public void saveProgress(JobId id, JobProgress progress) {
        Objects.requireNonNull(progress, "progress");
        writeOutput(id, output -> output.report(progress));
    }

    @Override
    public Optional<JobProgress> findProgress(JobId id) {
        Objects.requireNonNull(id, "id");
        return Optional.ofNullable(outputs.getOrDefault(id, Output.EMPTY).progress());
    }

    /**
     * Changes what a job has written. The job is looked up inside {@code compute}, and a purge removes
     * the job before its output, so a purged job never leaves an output behind.
     */
    private void writeOutput(JobId id, UnaryOperator<Output> change) {
        Objects.requireNonNull(id, "id");
        outputs.compute(id, (_, output) -> {
            if (!jobs.containsKey(id)) {
                throw new JobNotFoundException(id);
            }
            return change.apply(output == null ? Output.EMPTY : output);
        });
    }

    @Override
    public ServerStatus heartbeat(ServerInfo server) {
        Objects.requireNonNull(server, "server");
        Instant now = clock.instant();
        return servers.compute(server.id(), (id, known) -> known == null
                ? new ServerStatus(server, now, now)
                : new ServerStatus(server, known.firstHeartbeatAt(), max(known.firstHeartbeatAt(), now)));
    }

    @Override
    public List<ServerStatus> findServers() {
        return servers.values().stream().sorted(SERVER_ORDER).toList();
    }

    @Override
    public boolean removeServer(String serverId) {
        return servers.remove(Objects.requireNonNull(serverId, "serverId")) != null;
    }

    @Override
    public int removeServersSilentFor(Duration timeout) {
        requirePositive(timeout, "timeout");
        Instant cutoff = clock.instant().minus(timeout);
        int removed = 0;
        for (ServerStatus status : servers.values()) {
            if (!status.lastHeartbeatAt().isAfter(cutoff) && servers.remove(status.id(), status)) {
                removed++;
            }
        }
        return removed;
    }

    @Override
    public boolean acquireMaster(String serverId, Duration leaseDuration) {
        Objects.requireNonNull(serverId, "serverId");
        requirePositive(leaseDuration, "leaseDuration");
        Instant now = clock.instant();
        var acquired = new AtomicBoolean();
        master.updateAndGet(current -> {
            boolean free = current == null
                    || current.owner().equals(serverId)
                    || !now.isBefore(current.expiresAt());
            acquired.set(free);
            return free ? new MasterLease(serverId, now.plus(leaseDuration)) : current;
        });
        return acquired.get();
    }

    @Override
    public void releaseMaster(String serverId) {
        Objects.requireNonNull(serverId, "serverId");
        master.updateAndGet(current -> current != null && current.owner().equals(serverId) ? null : current);
    }

    // ---------------------------------------------------------------- recurring jobs

    @Override
    public RecurringJob saveRecurringJob(RecurringJobDefinition definition) {
        Objects.requireNonNull(definition, "definition");
        Instant now = clock.instant();
        return recurringJobs.compute(definition.id(), (id, stored) -> {
            if (stored == null) {
                return RecurringJob.create(definition, now).withVersion(1);
            }
            RecurringJob updated = stored.update(definition, now);
            return updated == stored ? stored : updated.withVersion(stored.version() + 1);
        });
    }

    @Override
    public Optional<RecurringJob> findRecurringJob(String id) {
        return Optional.ofNullable(recurringJobs.get(Objects.requireNonNull(id, "id")));
    }

    @Override
    public Page<RecurringJob> findRecurringJobs(PageRequest page) {
        Objects.requireNonNull(page, "page");
        List<RecurringJob> all = recurringJobs.values().stream()
                .sorted(Comparator.comparing(RecurringJob::id))
                .toList();
        return new Page<>(all.stream().skip(page.offset()).limit(page.limit()).toList(), all.size(), page);
    }

    @Override
    public List<RecurringJob> findDueRecurringJobs(Instant dueBy, int limit) {
        Objects.requireNonNull(dueBy, "dueBy");
        requireLimit(limit);
        return recurringJobs.values().stream()
                .filter(recurring -> !recurring.nextRunAt().isAfter(dueBy))
                .sorted(Comparator.comparing(RecurringJob::nextRunAt).thenComparing(RecurringJob::id))
                .limit(limit)
                .toList();
    }

    @Override
    public ScheduledRuns scheduleRecurringRuns(RecurringJob recurringJob, List<RecurringRun> newRuns,
            Instant nextRunAt) {
        Objects.requireNonNull(recurringJob, "recurringJob");
        Objects.requireNonNull(nextRunAt, "nextRunAt");
        var slots = new HashSet<Instant>();
        for (RecurringRun run : Objects.requireNonNull(newRuns, "runs")) {
            if (!slots.add(run.slot())) {
                throw new IllegalArgumentException("two runs of recurring job " + recurringJob.id()
                        + " are for slot " + run.slot());
            }
        }
        var created = new ArrayList<Job>(newRuns.size());
        // compute() locks the recurring job's entry, so the version check, the runs and the move of
        // the next run are one atomic step for every scheduler of this recurring job.
        RecurringJob stored = recurringJobs.compute(recurringJob.id(), (id, current) -> {
            if (current == null) {
                throw new RecurringJobNotFoundException(id);
            }
            if (current.version() != recurringJob.version()) {
                throw new RecurringJobVersionConflictException(id, recurringJob.version(), current.version());
            }
            for (RecurringRun run : newRuns) {
                Job job = run.job().withVersion(1);
                var key = new RunKey(id, run.slot());
                if (runs.putIfAbsent(key, job.id()) == null) {
                    runsByJob.put(job.id(), key);
                    jobs.put(job.id(), job);
                    created.add(job);
                }
            }
            return current.withNextRunAt(nextRunAt).withVersion(current.version() + 1);
        });
        return new ScheduledRuns(stored, created);
    }

    @Override
    public boolean deleteRecurringJob(String id) {
        Objects.requireNonNull(id, "id");
        boolean deleted = recurringJobs.remove(id) != null;
        runs.keySet().removeIf(key -> {
            if (!key.recurringJobId().equals(id)) {
                return false;
            }
            JobId job = runs.get(key);
            if (job != null) {
                runsByJob.remove(job, key);
            }
            return true;
        });
        return deleted;
    }

    private static Instant max(Instant a, Instant b) {
        return a.isAfter(b) ? a : b;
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

    private static void requirePurgeable(JobState state) {
        Objects.requireNonNull(state, "state");
        if (state != JobState.SUCCEEDED && state != JobState.FAILED && state != JobState.DELETED) {
            throw new IllegalArgumentException("only SUCCEEDED, FAILED and DELETED jobs can be purged, not "
                    + state);
        }
    }

    /**
     * Applies {@code change} to the stored job if it is still at the caller's version, and stores the
     * result at the next version. {@link ConcurrentHashMap#compute} makes the check and the write one
     * atomic step; an exception thrown inside leaves the entry untouched.
     */
    private Job write(Job job, UnaryOperator<Job> change) {
        Objects.requireNonNull(job, "job");
        return jobs.compute(job.id(), (id, stored) -> {
            if (stored == null) {
                throw new JobNotFoundException(id);
            }
            if (stored.version() != job.version()) {
                throw new JobVersionConflictException(id, job.version(), stored.version());
            }
            return change.apply(stored).withVersion(stored.version() + 1);
        });
    }
}
