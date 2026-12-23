# Storage SPI

Every place Milau can keep jobs implements `io.github.kigsmtua.milau.core.storage.JobStorage`. The contract is executable: a provider proves it conforms by passing the conformance suite in `milau-test-fixtures`.

## Operations

| Operation | What it does |
|---|---|
| `create(job)` | Stores a new `SCHEDULED` or `ENQUEUED` job at version 1. A taken id fails with `JobAlreadyExistsException`. |
| `createAll(jobs)` | Stores many new jobs at once: all of them, or none. A taken id fails with `JobAlreadyExistsException` and stores nothing. Backs `JobClient.enqueueAll`. |
| `claim(request)` | Atomically claims up to `limit` claimable jobs from one queue for one owner: `ENQUEUED` jobs, due `SCHEDULED` jobs, and `PROCESSING` jobs whose lease expired. Each becomes `PROCESSING` under a new lease with one more attempt. Jobs are taken earliest-ready first, ties broken by id. |
| `renewLease(job, duration)` | Extends a `PROCESSING` job's lease to now + `duration`: the worker's heartbeat. |
| `complete(job)` | `PROCESSING` → `SUCCEEDED`, and releases the lease. |
| `fail(job, failure)` | `PROCESSING` → `FAILED`, and releases the lease. |
| `reschedule(job, at, reason)` | → `SCHEDULED`, due at `at`, and releases any lease. This is how a retry with back-off is stored. |
| `enqueue(job, reason)` | → `ENQUEUED`, and releases any lease. |
| `release(job, reason)` | `PROCESSING` → `ENQUEUED`, releases the lease and takes back the attempt the claim counted. A server uses it for a job it stopped at shutdown. |
| `delete(job, reason)` | → `DELETED`, and releases any lease. The job is kept and can be restored. |
| `find(id)` | Reads one job. |
| `findByState(state, page)` | Reads one page of the jobs in a state, oldest first, with the total count. |
| `findExpiredLeases(limit)` | Reads `PROCESSING` jobs whose lease has expired, earliest expiry first: the orphans of crashed servers. |
| `purge(state, olderThan, limit)` | Removes for good up to `limit` `SUCCEEDED`, `FAILED` or `DELETED` jobs that entered their state at least `olderThan` ago. This is retention. Jobs that can still run cannot be purged. |

A running job's [log and progress](job-logs.md) are stored beside it:

| Operation | What it does |
|---|---|
| `appendLog(id, lines)` | Adds up to 1000 lines to the end of a job's log, numbering them on from the last line ever added. Keeps the job's latest 1000 lines. An unknown job fails with `JobNotFoundException`. |
| `findLog(id, afterSequence, limit)` | Reads the lines numbered after `afterSequence`, oldest first. |
| `saveProgress(id, progress)` | Replaces the job's progress, unless the stored one is a later run's. `Job.run()` numbers the runs: it goes up with every claim, even after a `release`, which takes the attempt back. An unknown job fails with `JobNotFoundException`. |
| `findProgress(id)` | Reads the progress last stored. |

[Background job servers](background-job-server.md) also coordinate through storage:

| Operation | What it does |
|---|---|
| `heartbeat(server)` | Stores a server, or refreshes it: it replaces what the server announced (`ServerInfo`: id, name, queues, worker count) and moves its last heartbeat to now. Returns the `ServerStatus` with the first and last heartbeat times. |
| `findServers()` | Reads every known server, oldest first. |
| `removeServer(id)` | Forgets a server, as it does when it shuts down. |
| `removeServersSilentFor(timeout)` | Forgets every server whose last heartbeat is at least `timeout` ago. |
| `acquireMaster(id, duration)` | Takes or renews the master lease. It succeeds if there is no master, the caller is the master already, or the master's lease has expired. |
| `releaseMaster(id)` | Gives up the master lease, if the caller holds it. |

## Rules every provider keeps

1. **Optimistic versioning on every write.** A write passes the `Job` the caller last read. It succeeds only if the stored job is still at that version, and the stored job then moves to the next version. A stale writer gets `JobVersionConflictException` and nothing changes. A missing job gets `JobNotFoundException`.
2. **The state machine is enforced in one place.** Providers apply moves with the methods of `Job` (`claim`, `succeed`, `fail`, `schedule`, `enqueue`, `delete`, `renewLease`) to the *stored* job, so every provider refuses the same illegal moves (see [job states](job-states.md)).
3. **Leased claims are exclusive.** While a job's lease is valid no claim takes it, and no two concurrent claims ever take the same job. Once the lease expires the job is claimable again. The former holder's writes then fail on the version check, because the new claim moved the version on.
4. **One time line.** All times come from the provider's `Clock`, so due times and lease expiry are judged consistently. The conformance suite drives that clock.
5. **Thread-safe.** Providers are called from many threads, virtual or platform, at once.
6. **One master.** `acquireMaster` is atomic: at most one server holds a valid master lease at any time, however many ask at once.
7. **Logs and progress stay out of the job.** Writing them neither checks nor changes the job's version, so a job can log while its lease is renewed. `appendLog` is atomic: concurrent calls for one job neither share numbers nor mix their lines. Purging a job removes both.

A lease that has expired can still be renewed, completed or failed while no other claim has taken the job. The version check proves nobody did, so the work is not thrown away.

## Recurring jobs

A provider that can keep [recurring jobs](scheduling.md) also implements `RecurringJobStorage`, which extends `JobStorage`. Every provider does. A background job server whose handlers declare `@Recurring` jobs needs one.

| Operation | What it does |
|---|---|
| `saveRecurringJob(definition)` | Creates or updates the recurring job with the definition's id, and returns it. A new one is due at its schedule's first slot after now. Saving an equal definition changes nothing; a changed schedule moves the next run to the new schedule's first slot after now; any other change keeps it. Each change raises the version. |
| `findRecurringJob(id)`, `findRecurringJobs(page)` | Read one recurring job, or a page of them ordered by id. |
| `findDueRecurringJobs(dueBy, limit)` | Reads the recurring jobs whose next run is at or before `dueBy`, earliest first. |
| `scheduleRecurringRuns(recurringJob, runs, nextRunAt)` | In one atomic step, stores the runs, each a new job for one slot, skipping any slot that already has a run, and moves the next run to `nextRunAt`. Returns the recurring job at its next version and the runs it created. Fails, storing nothing, with `RecurringJobVersionConflictException` if the recurring job changed since it was read, and with `RecurringJobNotFoundException` if it was deleted. |
| `deleteRecurringJob(id)` | Deletes a recurring job. Its runs are kept. |

The rule that makes runs exactly once: **a recurring job id and slot have at most one run**, even when the recurring job is saved again in between. Two masters that race, or one that retries after a crash, cannot make a second run for a slot. The record of a slot's run goes when the run is purged; by then the recurring job's next run is long past that slot.

## Writing a provider

Extend the suite and give it a fresh, empty storage on the clock it passes in:

```java
class MyJobStorageConformanceTest extends JobStorageConformanceTest {

    @Override
    protected JobStorage createStorage(Clock clock) {
        return new MyJobStorage(freshDatabase(), clock);
    }

    @Override
    protected void destroyStorage(JobStorage storage) {
        // optional: drop the database
    }
}
```

A provider that implements `RecurringJobStorage` extends `RecurringJobStorageConformanceTest` instead, which adds the recurring job tests to the same suite, including racing schedulers that must make exactly one run per slot.

The suite covers creation, bulk creation, claim order, due times, lease expiry and renewal, every state-changing write, stale and unknown writes, paging, expired leases, purging, job logs and progress, the server registry, the master lease, and concurrency. Its concurrency tests run claimers on virtual threads and prove four things: no job is claimed twice while its lease is valid, every expired lease is retaken exactly once, racing writers of one version have exactly one winner, and servers that ask at once elect exactly one master.

## Providers

- `InMemoryJobStorage` in `milau-core`, described below.
- `PostgresJobStorage` in `milau-storage-postgres`, for PostgreSQL 16 or later: see [PostgreSQL storage](storage-postgres.md).
- `RedisJobStorage` in `milau-storage-redis`, for Redis 7 or later: see [Redis storage](storage-redis.md).

`milau-test-fixtures` also has helpers for testing servers on a provider: `FaultyJobStorage`, which fails every call while it is down, and the `ExecutionJournal`, `ChaosJob` and `ChaosJobHandler` that the chaos tests use.

## The in-memory provider

`InMemoryJobStorage` in `milau-core` passes the full suite and is meant for tests and local development. It takes no locks: each job is one entry in a `ConcurrentHashMap`, and every write is an atomic compare-and-set on that entry, guarded by the version. A claim scans for claimable jobs and takes each one with a compare-and-set, skipping any that another claimer took first. That is the in-memory equivalent of `SELECT … FOR UPDATE SKIP LOCKED`, and it never blocks a virtual thread's carrier. Because a claim scans every job, it is not meant for production volumes.
