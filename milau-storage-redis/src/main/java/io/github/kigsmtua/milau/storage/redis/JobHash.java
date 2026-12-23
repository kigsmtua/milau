package io.github.kigsmtua.milau.storage.redis;

import static io.github.kigsmtua.milau.storage.redis.Replies.micros;
import static io.github.kigsmtua.milau.storage.redis.Replies.string;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobDescriptor;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.Lease;
import io.github.kigsmtua.milau.core.json.JobRecordJson;
import io.github.kigsmtua.milau.core.storage.JobStorageException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * How a {@link Job} is kept in its hash, {@code {name}:job:<id>}:
 *
 * <pre>
 * type, queue, name, args, max_retries   the descriptor's fields; args is kept as written
 * labels, metadata                       the descriptor's labels and metadata, as JSON
 * created_at                             the descriptor's creation time, ISO-8601
 * state, version, attempt                the current state, the optimistic-locking version, the attempts
 * lease_owner, lease_expires_at          the lease while PROCESSING (ISO-8601), otherwise empty
 * history                                every state change, as the JSON of {@link JobRecordJson}
 * ready_at, updated_at                   when it is claimable and when its state last changed, in epoch
 *                                        microseconds; ready_at is empty when the job never will be
 * run_of, run_slot                       for the run of a recurring job: its id and slot
 * log_sequence                           how many lines were ever added to the job's log
 * progress_attempt, progress_done,       the progress last reported, by which attempt and when, in epoch
 * progress_total, progress_at            microseconds; missing until the job reports any
 * staged                                 1 while a large {@code createAll} has stored but not yet
 *                                        published the job
 * </pre>
 *
 * <p>The scripts read a job as its id followed by {@link #FIELDS}, the order {@code read_job} in
 * {@code common.lua} uses too.
 */
final class JobHash {

    /** The fields a job is read from, after its id. */
    static final String[] FIELDS = {"type", "queue", "name", "args", "labels", "metadata", "max_retries",
        "created_at", "version", "attempt", "lease_owner", "lease_expires_at", "history", "staged"};

    /** How many script arguments describe one new job: NEW_JOB_ARGS in {@code common.lua}. */
    static final int NEW_JOB_ARGS = 13;

    /** How many script arguments describe one write: see {@code write.lua}. */
    static final int WRITE_ARGS = 11;

    private final JobRecordJson json;

    JobHash(JobRecordJson json) {
        this.json = Objects.requireNonNull(json, "json");
    }

    /** Adds the {@value #NEW_JOB_ARGS} arguments that describe a new job. */
    void addNewJob(List<String> args, Job job) {
        JobDescriptor descriptor = job.descriptor();
        int before = args.size();
        args.add(descriptor.id().toString());
        args.add(descriptor.type());
        args.add(descriptor.queue());
        args.add(descriptor.name());
        args.add(descriptor.args());
        args.add(json.writeStrings(descriptor.labels()));
        args.add(json.writeMetadata(descriptor.metadata()));
        args.add(Integer.toString(descriptor.maxRetries()));
        args.add(descriptor.createdAt().toString());
        args.add(job.state().name());
        args.add(json.writeHistory(job.history()));
        args.add(job.readyAt().map(Replies::micros).orElse(""));
        args.add(micros(job.updatedAt()));
        assert args.size() - before == NEW_JOB_ARGS;
    }

    /** Adds the {@value #WRITE_ARGS} arguments that write {@code next} over the job at {@code expectedVersion}. */
    void addWrite(List<String> args, Job next, long expectedVersion) {
        Lease lease = next.lease();
        int before = args.size();
        args.add(next.id().toString());
        args.add(Long.toString(expectedVersion));
        args.add(next.state().name());
        args.add(Long.toString(next.version()));
        args.add(Integer.toString(next.attempt()));
        args.add(lease == null ? "" : lease.owner());
        args.add(lease == null ? "" : lease.expiresAt().toString());
        args.add(json.writeHistory(next.history()));
        args.add(next.readyAt().map(Replies::micros).orElse(""));
        args.add(lease == null ? "" : micros(lease.expiresAt()));
        args.add(micros(next.updatedAt()));
        assert args.size() - before == WRITE_ARGS;
    }

    /**
     * Rebuilds a job from its id followed by the {@link #FIELDS}.
     *
     * @return the job, or empty if there is none or it is staged
     * @throws JobStorageException if the hash cannot be read
     */
    Optional<Job> read(List<?> row) {
        String id = string(row, 0);
        String type = string(row, 1);
        if (type == null || "1".equals(string(row, 14))) {
            return Optional.empty();
        }
        try {
            var descriptor = new JobDescriptor(
                    JobId.parse(id),
                    type,
                    string(row, 2),
                    string(row, 3),
                    string(row, 4),
                    json.readStrings(string(row, 5)),
                    json.readMetadata(string(row, 6)),
                    Integer.parseInt(string(row, 7)),
                    Instant.parse(string(row, 8)));
            String owner = string(row, 11);
            Lease lease = owner == null || owner.isEmpty()
                    ? null
                    : new Lease(owner, Instant.parse(string(row, 12)));
            return Optional.of(new Job(descriptor, Long.parseLong(string(row, 9)), Integer.parseInt(string(row, 10)),
                    json.readHistory(string(row, 13)), lease));
        } catch (RuntimeException e) {
            throw new JobStorageException("job " + id + " is stored in a form this version of Milau cannot read", e);
        }
    }
}
