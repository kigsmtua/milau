package io.github.kigsmtua.milau.testing.server;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobFailure;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobLogLine;
import io.github.kigsmtua.milau.core.job.JobProgress;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.storage.ClaimRequest;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.JobStorageException;
import io.github.kigsmtua.milau.core.storage.Page;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.core.storage.ServerInfo;
import io.github.kigsmtua.milau.core.storage.ServerStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * A {@link JobStorage} that passes every call to another one until a test takes it {@link #down()}:
 * from then on every call fails with a {@link JobStorageException}, as if the database were
 * unreachable, until {@link #up()}. Thread-safe.
 */
public final class FaultyJobStorage implements JobStorage {

    private final JobStorage delegate;
    private volatile boolean down;

    /**
     * Wraps a storage.
     *
     * @param delegate the storage calls go to while this one is up
     */
    public FaultyJobStorage(JobStorage delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    /** Makes every call fail until {@link #up()}. */
    public void down() {
        down = true;
    }

    /** Passes calls on again. */
    public void up() {
        down = false;
    }

    /**
     * Tells whether calls fail.
     *
     * @return {@code true} while down
     */
    public boolean isDown() {
        return down;
    }

    @Override
    public Job create(Job job) {
        return call(() -> delegate.create(job));
    }

    @Override
    public List<Job> createAll(List<Job> jobs) {
        return call(() -> delegate.createAll(jobs));
    }

    @Override
    public List<Job> claim(ClaimRequest request) {
        return call(() -> delegate.claim(request));
    }

    @Override
    public Job renewLease(Job job, Duration leaseDuration) {
        return call(() -> delegate.renewLease(job, leaseDuration));
    }

    @Override
    public Job complete(Job job) {
        return call(() -> delegate.complete(job));
    }

    @Override
    public Job fail(Job job, JobFailure failure) {
        return call(() -> delegate.fail(job, failure));
    }

    @Override
    public Job reschedule(Job job, Instant scheduledAt, String reason) {
        return call(() -> delegate.reschedule(job, scheduledAt, reason));
    }

    @Override
    public Job enqueue(Job job, String reason) {
        return call(() -> delegate.enqueue(job, reason));
    }

    @Override
    public Job release(Job job, String reason) {
        return call(() -> delegate.release(job, reason));
    }

    @Override
    public Job delete(Job job, String reason) {
        return call(() -> delegate.delete(job, reason));
    }

    @Override
    public Optional<Job> find(JobId id) {
        return call(() -> delegate.find(id));
    }

    @Override
    public Page<Job> findByState(JobState state, PageRequest page) {
        return call(() -> delegate.findByState(state, page));
    }

    @Override
    public List<Job> findExpiredLeases(int limit) {
        return call(() -> delegate.findExpiredLeases(limit));
    }

    @Override
    public int purge(JobState state, Duration olderThan, int limit) {
        return call(() -> delegate.purge(state, olderThan, limit));
    }

    @Override
    public void appendLog(JobId id, List<JobLogLine> lines) {
        call(() -> {
            delegate.appendLog(id, lines);
            return null;
        });
    }

    @Override
    public List<JobLogLine> findLog(JobId id, long afterSequence, int limit) {
        return call(() -> delegate.findLog(id, afterSequence, limit));
    }

    @Override
    public void saveProgress(JobId id, JobProgress progress) {
        call(() -> {
            delegate.saveProgress(id, progress);
            return null;
        });
    }

    @Override
    public Optional<JobProgress> findProgress(JobId id) {
        return call(() -> delegate.findProgress(id));
    }

    @Override
    public ServerStatus heartbeat(ServerInfo server) {
        return call(() -> delegate.heartbeat(server));
    }

    @Override
    public List<ServerStatus> findServers() {
        return call(delegate::findServers);
    }

    @Override
    public boolean removeServer(String serverId) {
        return call(() -> delegate.removeServer(serverId));
    }

    @Override
    public int removeServersSilentFor(Duration timeout) {
        return call(() -> delegate.removeServersSilentFor(timeout));
    }

    @Override
    public boolean acquireMaster(String serverId, Duration leaseDuration) {
        return call(() -> delegate.acquireMaster(serverId, leaseDuration));
    }

    @Override
    public void releaseMaster(String serverId) {
        call(() -> {
            delegate.releaseMaster(serverId);
            return null;
        });
    }

    private <T> T call(Supplier<T> operation) {
        if (down) {
            throw new JobStorageException("storage is down (simulated by FaultyJobStorage)");
        }
        return operation.get();
    }
}
