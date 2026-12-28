package io.github.kigsmtua.milau.micrometer;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobFailure;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobLogLine;
import io.github.kigsmtua.milau.core.job.JobProgress;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.storage.ClaimRequest;
import io.github.kigsmtua.milau.core.storage.JobAlreadyExistsException;
import io.github.kigsmtua.milau.core.storage.JobNotFoundException;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.JobVersionConflictException;
import io.github.kigsmtua.milau.core.storage.Page;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.core.storage.RecurringJobNotFoundException;
import io.github.kigsmtua.milau.core.storage.RecurringJobVersionConflictException;
import io.github.kigsmtua.milau.core.storage.ServerInfo;
import io.github.kigsmtua.milau.core.storage.ServerStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Passes every call to another storage, times it, and counts the jobs it creates, completes, retries
 * and fails once storage has stored them.
 *
 * @param <S> the kind of storage it measures
 */
class MeteredJobStorage<S extends JobStorage> implements JobStorage {

    final S delegate;
    final MilauMetrics metrics;

    MeteredJobStorage(S delegate, MilauMetrics metrics) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.metrics = metrics;
    }

    final <T> T timed(String operation, Supplier<T> call) {
        long started = System.nanoTime();
        String outcome = "error";
        try {
            T result = call.get();
            outcome = "success";
            return result;
        } catch (JobVersionConflictException | JobNotFoundException | JobAlreadyExistsException
                | RecurringJobVersionConflictException | RecurringJobNotFoundException
                | IllegalStateException | IllegalArgumentException e) {
            outcome = "refused";
            throw e;
        } finally {
            Duration time = Duration.ofNanos(System.nanoTime() - started);
            String result = outcome;
            metrics.record(m -> m.storageCall(operation, result, time));
        }
    }

    @Override
    public Job create(Job job) {
        Job stored = timed("create", () -> delegate.create(job));
        metrics.record(m -> m.enqueued(stored));
        return stored;
    }

    @Override
    public List<Job> createAll(List<Job> jobs) {
        List<Job> stored = timed("createAll", () -> delegate.createAll(jobs));
        metrics.record(m -> stored.forEach(m::enqueued));
        return stored;
    }

    @Override
    public List<Job> claim(ClaimRequest request) {
        return timed("claim", () -> delegate.claim(request));
    }

    @Override
    public Job renewLease(Job job, Duration leaseDuration) {
        return timed("renewLease", () -> delegate.renewLease(job, leaseDuration));
    }

    @Override
    public Job complete(Job job) {
        Job stored = timed("complete", () -> delegate.complete(job));
        metrics.record(m -> m.succeeded(stored));
        return stored;
    }

    @Override
    public Job fail(Job job, JobFailure failure) {
        Job stored = timed("fail", () -> delegate.fail(job, failure));
        metrics.record(m -> m.failed(stored));
        return stored;
    }

    @Override
    public Job reschedule(Job job, Instant scheduledAt, String reason) {
        Job stored = timed("reschedule", () -> delegate.reschedule(job, scheduledAt, reason));
        if (job.state() == JobState.PROCESSING) {
            // A server ends a failed attempt this way; from any other state a person moved the job.
            metrics.record(m -> m.retried(stored));
        }
        return stored;
    }

    @Override
    public Job enqueue(Job job, String reason) {
        return timed("enqueue", () -> delegate.enqueue(job, reason));
    }

    @Override
    public Job release(Job job, String reason) {
        return timed("release", () -> delegate.release(job, reason));
    }

    @Override
    public Job delete(Job job, String reason) {
        return timed("delete", () -> delegate.delete(job, reason));
    }

    @Override
    public Optional<Job> find(JobId id) {
        return timed("find", () -> delegate.find(id));
    }

    @Override
    public Page<Job> findByState(JobState state, PageRequest page) {
        return timed("findByState", () -> delegate.findByState(state, page));
    }

    @Override
    public List<Job> findExpiredLeases(int limit) {
        return timed("findExpiredLeases", () -> delegate.findExpiredLeases(limit));
    }

    @Override
    public int purge(JobState state, Duration olderThan, int limit) {
        return timed("purge", () -> delegate.purge(state, olderThan, limit));
    }

    @Override
    public void appendLog(JobId id, List<JobLogLine> lines) {
        timed("appendLog", () -> {
            delegate.appendLog(id, lines);
            return null;
        });
    }

    @Override
    public List<JobLogLine> findLog(JobId id, long afterSequence, int limit) {
        return timed("findLog", () -> delegate.findLog(id, afterSequence, limit));
    }

    @Override
    public void saveProgress(JobId id, JobProgress progress) {
        timed("saveProgress", () -> {
            delegate.saveProgress(id, progress);
            return null;
        });
    }

    @Override
    public Optional<JobProgress> findProgress(JobId id) {
        return timed("findProgress", () -> delegate.findProgress(id));
    }

    @Override
    public ServerStatus heartbeat(ServerInfo server) {
        return timed("heartbeat", () -> delegate.heartbeat(server));
    }

    @Override
    public List<ServerStatus> findServers() {
        return timed("findServers", () -> delegate.findServers());
    }

    @Override
    public boolean removeServer(String serverId) {
        return timed("removeServer", () -> delegate.removeServer(serverId));
    }

    @Override
    public int removeServersSilentFor(Duration timeout) {
        return timed("removeServersSilentFor", () -> delegate.removeServersSilentFor(timeout));
    }

    @Override
    public boolean acquireMaster(String serverId, Duration leaseDuration) {
        return timed("acquireMaster", () -> delegate.acquireMaster(serverId, leaseDuration));
    }

    @Override
    public void releaseMaster(String serverId) {
        timed("releaseMaster", () -> {
            delegate.releaseMaster(serverId);
            return null;
        });
    }

    @Override
    public String toString() {
        return "Metered[" + delegate + "]";
    }
}
