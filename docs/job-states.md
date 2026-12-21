# Job states

Every Milau job is in one of six states. `JobState` holds the table of allowed moves. `Job` refuses any other move with `IllegalJobStateTransitionException`, and the tests check every one of the 36 pairs.

| State | Meaning | Claimable |
|---|---|---|
| `SCHEDULED` | Waiting for its due time. | once due |
| `ENQUEUED` | Ready now. | yes |
| `PROCESSING` | Claimed by a worker that holds a lease on it. | once the lease expires |
| `SUCCEEDED` | Finished without error. | no |
| `FAILED` | Failed and will not be retried automatically. | no |
| `DELETED` | Deleted: kept for inspection and restorable until retention removes it. | no |

A new job starts `SCHEDULED` or `ENQUEUED`.

## Allowed moves

| from \ to | SCHEDULED | ENQUEUED | PROCESSING | SUCCEEDED | FAILED | DELETED |
|---|:-:|:-:|:-:|:-:|:-:|:-:|
| **SCHEDULED** | ✓ | ✓ | | | | ✓ |
| **ENQUEUED** | ✓ | | ✓ | | | ✓ |
| **PROCESSING** | ✓ | ✓ | | ✓ | ✓ | ✓ |
| **SUCCEEDED** | ✓ | ✓ | | | | ✓ |
| **FAILED** | ✓ | ✓ | | | | ✓ |
| **DELETED** | ✓ | ✓ | | | | |

Why each move exists:

- **→ PROCESSING only from ENQUEUED.** A claim is the only way to start running a job. A due `SCHEDULED` job, or a `PROCESSING` job whose lease expired, is claimed by first moving it to `ENQUEUED` (reason `scheduled time reached` or `lease expired`) and then to `PROCESSING`, both at the claim time. The history therefore always says why a job became ready.
- **→ SUCCEEDED / FAILED only from PROCESSING.** Only the worker running a job can report how it ended.
- **PROCESSING → SCHEDULED** is a retry after a back-off. **PROCESSING → ENQUEUED** requeues a job at once, as a claim does when a lease has expired, or as a server's release does when it shuts down.
- **SCHEDULED → SCHEDULED** moves a due time. No other state moves to itself.
- **SUCCEEDED / FAILED / DELETED → SCHEDULED or ENQUEUED** runs a job again, for example from a dashboard.
- **→ DELETED from any other state.** Deleting a `PROCESSING` job releases its lease. The worker's next write then fails with a version conflict, which tells it the job was taken away.

Nothing moves *out of* `DELETED` except a restore to `SCHEDULED` or `ENQUEUED`. Removing jobs for good is retention, not a state move: storage's `purge` removes finished jobs, and the [background job server](background-job-server.md) uses it to delete `SUCCEEDED` and `DELETED` jobs after their retention periods. `FAILED` jobs are kept.

## History

Each move appends a `StateChange` to the job's history: a sealed type with one record per state, each with the time of the move and its facts.

| Record | Facts |
|---|---|
| `Scheduled` | `scheduledAt` (when it becomes due), `reason` |
| `Enqueued` | `reason` |
| `Processing` | `owner` (the worker), `attempt` (counting from 1) |
| `Succeeded` | – |
| `Failed` | `failure`: `type`, `message`, `details` |
| `Deleted` | `reason` |

The last entry is the current state. History is never rewritten, and a job built from a history that breaks the table is refused.

## Attempts and leases

- `attempt` counts claims: it goes up by one each time the job moves to `PROCESSING`, so a job retaken after its lease expired starts a new attempt. The one exception is a release (`Job.release`), which a server uses for a job it stopped while shutting down: the job goes back to `ENQUEUED` and its attempt goes back down by one, so the next claim starts the same attempt again.
- A `PROCESSING` job holds a `Lease(owner, expiresAt)`, and only a `PROCESSING` job holds one. The lease is valid while the time is before `expiresAt`. From `expiresAt` on, the job can be claimed again. Renewing the lease (the worker's heartbeat) changes `expiresAt` without a state change.
- `maxRetries` is the descriptor's retry limit. The decision to retry or fail belongs to the [background job server](background-job-server.md); storage only applies the move it is given. A job gets at most `maxRetries + 1` attempts, attempts whose server crashed included. Runs released at a graceful shutdown do not count, so delivery is at-least-once: an interrupted job may run again.
