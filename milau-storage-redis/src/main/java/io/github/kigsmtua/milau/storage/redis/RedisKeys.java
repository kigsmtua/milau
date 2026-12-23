package io.github.kigsmtua.milau.storage.redis;

import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobState;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The names of the keys one {@link RedisJobStorage} keeps. Every key starts with {@code {name}:},
 * where {@code name} is the storage's key prefix. The braces make the prefix a hash tag, so every key
 * of one storage lives in the same hash slot and a Lua script may touch any of them.
 *
 * <pre>
 * {name}:job:&lt;id&gt;               hash: one job
 * {name}:job-log:&lt;id&gt;           list: a job's latest log lines, oldest first
 * {name}:state:&lt;STATE&gt;          sorted set: the jobs in a state, by id
 * {name}:ready:&lt;queue&gt;          sorted set: a queue's claimable jobs, by when they are ready
 * {name}:leases                 sorted set: PROCESSING jobs, by lease expiry
 * {name}:ended:&lt;STATE&gt;          sorted set: SUCCEEDED, FAILED or DELETED jobs, by when they got there
 * {name}:server:&lt;id&gt;            hash: one server
 * {name}:servers                sorted set: the servers, by last heartbeat
 * {name}:master                 hash: the master lease
 * {name}:recurring-job:&lt;id&gt;     hash: one recurring job
 * {name}:recurring              sorted set: the recurring jobs, by id
 * {name}:recurring-due          sorted set: the recurring jobs, by next run
 * {name}:recurring-runs:&lt;id&gt;    hash: a recurring job's slots that have a run, and the run's job id
 * </pre>
 *
 * <p>The Lua scripts build the same names from the prefix they are given.
 */
final class RedisKeys {

    /** What a key prefix may hold: no braces, which would break the hash tag, and no glob characters. */
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._:-]{1,64}");

    private final String name;
    private final String prefix;

    RedisKeys(String name) {
        this.name = requireName(name);
        this.prefix = "{" + name + "}:";
    }

    static String requireName(String name) {
        Objects.requireNonNull(name, "keyPrefix");
        if (!NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("a key prefix is 1 to 64 letters, digits, '.', '_', ':' or '-': "
                    + name);
        }
        return name;
    }

    /** The prefix as given to the builder, without braces. */
    String name() {
        return name;
    }

    /** What every key starts with: {@code {name}:}. Every script gets it as its first argument. */
    String prefix() {
        return prefix;
    }

    /** A {@code SCAN MATCH} pattern for every key of this storage. */
    String pattern() {
        return prefix + "*";
    }

    String job(JobId id) {
        return prefix + "job:" + id;
    }

    String jobLog(JobId id) {
        return prefix + "job-log:" + id;
    }

    String state(JobState state) {
        return prefix + "state:" + state.name();
    }

    String ready(String queue) {
        return prefix + "ready:" + queue;
    }

    String leases() {
        return prefix + "leases";
    }

    String ended(JobState state) {
        return prefix + "ended:" + state.name();
    }

    String server(String id) {
        return prefix + "server:" + id;
    }

    String servers() {
        return prefix + "servers";
    }

    String master() {
        return prefix + "master";
    }

    String recurringJob(String id) {
        return prefix + "recurring-job:" + id;
    }

    String recurringJobs() {
        return prefix + "recurring";
    }

    String recurringDue() {
        return prefix + "recurring-due";
    }
}
