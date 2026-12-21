package io.github.kigsmtua.milau.core.storage.memory;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobFailure;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.storage.ClaimRequest;
import io.github.kigsmtua.milau.core.storage.JobAlreadyExistsException;
import io.github.kigsmtua.milau.core.storage.JobNotFoundException;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.JobVersionConflictException;
import io.github.kigsmtua.milau.core.storage.Page;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.core.storage.ServerInfo;
import io.github.kigsmtua.milau.core.storage.ServerStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

/**
 * A {@link JobStorage} that keeps jobs in memory, for tests and local development. Jobs do not
 * survive the JVM.
 *
 * <p>It takes no locks, so it never blocks a virtual thread's carrier. Each job is one entry in a
 * {@link ConcurrentHashMap} holding an immutable {@link Job}; every write is an atomic
 * compare-and-set on that entry, guarded by the job's version. A claim scans for claimable jobs and
 * takes each with a compare-and-set, skipping any job another claimer took first, which is the
 * in-memory equivalent of {@code SELECT ... FOR UPDATE SKIP LOCKED}. A claim scans every job, so it
 * suits the job counts of tests and development, not production.
 */
public final class InMemoryJobStorage implements JobStorage {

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
    private final ConcurrentHashMap<String, ServerStatus> servers = new ConcurrentHashMap<>();
    private final AtomicReference<MasterLease> master = new AtomicReference<>();
    private final Clock clock;

    /** The master lease: who holds it and until when. */
    private record MasterLease(String owner, Instant expiresAt) {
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
        Objects.requireNonNull(job, "job");
        if (job.version() != 0 || job.history().size() != 1) {
            throw new IllegalArgumentException(
                    "job " + job.id() + " is not new: version " + job.version()
                            + ", " + job.history().size() + " state changes");
        }
        Job stored = job.withVersion(1);
        if (jobs.putIfAbsent(job.id(), stored) != null) {
            throw new JobAlreadyExistsException(job.id());
        }
        return stored;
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
                removed++;
            }
        }
        return removed;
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
