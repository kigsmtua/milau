# Storage SPI

Every place Milau can keep jobs implements `io.github.kigsmtua.milau.core.storage.JobStorage`. The contract is executable: a provider proves it conforms by passing the conformance suite in `milau-test-fixtures`.

## Operations

| Operation | What it does |
|---|---|
| `create(job)` | Stores a new `SCHEDULED` or `ENQUEUED` job at version 1. A taken id fails with `JobAlreadyExistsException`. |
| `claim(request)` | Atomically claims up to `limit` claimable jobs from one queue for one owner: `ENQUEUED` jobs, due `SCHEDULED` jobs, and `PROCESSING` jobs whose lease expired. Each becomes `PROCESSING` under a new lease with one more attempt. Jobs are taken earliest-ready first, ties broken by id. |
| `renewLease(job, duration)` | Extends a `PROCESSING` job's lease to now + `duration`: the worker's heartbeat. |
| `complete(job)` | `PROCESSING` → `SUCCEEDED`, and releases the lease. |
| `fail(job, failure)` | `PROCESSING` → `FAILED`, and releases the lease. |
| `reschedule(job, at, reason)` | → `SCHEDULED`, due at `at`, and releases any lease. This is how a retry with back-off is stored. |
| `enqueue(job, reason)` | → `ENQUEUED`, and releases any lease. |
| `delete(job, reason)` | → `DELETED`, and releases any lease. The job is kept and can be restored. |
| `find(id)` | Reads one job. |
| `findByState(state, page)` | Reads one page of the jobs in a state, oldest first, with the total count. |

## Rules every provider keeps

1. **Optimistic versioning on every write.** A write passes the `Job` the caller last read. It succeeds only if the stored job is still at that version, and the stored job then moves to the next version. A stale writer gets `JobVersionConflictException` and nothing changes. A missing job gets `JobNotFoundException`.
2. **The state machine is enforced in one place.** Providers apply moves with the methods of `Job` (`claim`, `succeed`, `fail`, `schedule`, `enqueue`, `delete`, `renewLease`) to the *stored* job, so every provider refuses the same illegal moves (see [job states](job-states.md)).
3. **Leased claims are exclusive.** While a job's lease is valid no claim takes it, and no two concurrent claims ever take the same job. Once the lease expires the job is claimable again. The former holder's writes then fail on the version check, because the new claim moved the version on.
4. **One time line.** All times come from the provider's `Clock`, so due times and lease expiry are judged consistently. The conformance suite drives that clock.
5. **Thread-safe.** Providers are called from many threads, virtual or platform, at once.

A lease that has expired can still be renewed, completed or failed while no other claim has taken the job. The version check proves nobody did, so the work is not thrown away.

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

The suite covers creation, claim order, due times, lease expiry and renewal, every state-changing write, stale and unknown writes, paging, and concurrency. Its concurrency tests run claimers on virtual threads and prove that no job is claimed twice while its lease is valid, that every expired lease is retaken exactly once, and that racing writers of one version have exactly one winner.

## Providers

- `InMemoryJobStorage` in `milau-core`, described below.
- `PostgresJobStorage` in `milau-storage-postgres`, for PostgreSQL 16 or later: see [PostgreSQL storage](storage-postgres.md).

## The in-memory provider

`InMemoryJobStorage` in `milau-core` passes the full suite and is meant for tests and local development. It takes no locks: each job is one entry in a `ConcurrentHashMap`, and every write is an atomic compare-and-set on that entry, guarded by the version. A claim scans for claimable jobs and takes each one with a compare-and-set, skipping any that another claimer took first. That is the in-memory equivalent of `SELECT … FOR UPDATE SKIP LOCKED`, and it never blocks a virtual thread's carrier. Because a claim scans every job, it is not meant for production volumes.
