# PostgreSQL storage

`milau-storage-postgres` keeps jobs in PostgreSQL 16 or later. `PostgresJobStorage` implements the [storage SPI](storage-spi.md) and passes the full conformance suite on PostgreSQL 16 and 18.

```java
HikariDataSource dataSource = new HikariDataSource(config); // any DataSource; a pool is best

PostgresJobStorage storage = PostgresJobStorage.builder(dataSource)
        .schema("milau")          // default: public
        .build();                 // applies pending migrations

JobClient client = new JobClient(storage);
client.enqueue(new SendWelcomeEmail(42));
```

The module depends only on `milau-core` and the PostgreSQL JDBC driver. Bring your own `DataSource`: it brings no connection pool of its own.

## Builder options

| Option | Default | What it does |
|---|---|---|
| `schema(String)` | `public` | The schema that holds Milau's tables: a lowercase identifier of letters, digits and underscores. It is created on startup if it does not exist. |
| `clock(Clock)` | system UTC | Stamps every state change and judges due times and lease expiry. Run every node with a synchronized clock. |
| `jsonMapper(JsonMapper)` | `JacksonJsonMapper` | Writes and reads the stored state history and metadata. |
| `applyMigrations(boolean)` | `true` | Whether `build()` applies pending migrations. With `false`, `build()` only checks that the schema is up to date. |

## Schema and migrations

The schema is managed by plain SQL files shipped in the module under `io/github/kigsmtua/milau/storage/postgres/migrations/`, named `V<version>__<name>.sql`. On `build()` the provider:

1. takes a transaction-level advisory lock for the schema, so nodes that start at the same time apply each migration once;
2. creates the schema if it is missing, and the `milau_schema_migrations` table that records applied migrations;
3. applies every pending migration in order, and records each one's SHA-256 checksum.

All of this runs in one transaction, so a failed migration leaves the schema as it was. A migration that changed after it was applied is refused at startup. Migrations recorded by a newer Milau are left alone, so older nodes keep running during a rolling upgrade. To apply the SQL yourself, run the files in order with `search_path` set to your schema, record them in `milau_schema_migrations`, and build with `applyMigrations(false)`.

Version 1 creates `milau_jobs`, with one row per job:

| Column | Holds |
|---|---|
| `id`, `type`, `queue`, `name`, `args`, `labels`, `metadata`, `max_retries`, `created_at` | The [job descriptor](job-descriptor.md). `args` is kept as text, so it reads back exactly as written. |
| `state`, `version`, `attempt` | The current state, the optimistic-locking version and the attempt count. |
| `ready_at` | When the job becomes claimable: its enqueue time, due time or lease expiry. Null when it is `SUCCEEDED`, `FAILED` or `DELETED`. |
| `lease_owner`, `lease_expires_at` | The lease, while the job is `PROCESSING`. |
| `updated_at`, `history` | When the state last changed, and every state change as a JSON array. |

`metadata` and `history` are `json`, not `jsonb`, because `jsonb` refuses the `\u0000` escape that a job's strings may contain. Two indexes serve the queries: `milau_jobs_claim_idx` on `(queue, ready_at, id)` for the claimable jobs, and `milau_jobs_state_idx` on `(state, id)` for queries by state.

Version 2 adds what [background job servers](background-job-server.md) need:

| Object | Holds |
|---|---|
| `milau_servers` | One row per server: `id`, `name`, `queues`, `worker_count`, `first_heartbeat_at` and `last_heartbeat_at`. A heartbeat is one `INSERT … ON CONFLICT DO UPDATE`. |
| `milau_master` | At most one row: the master lease's `owner` and `expires_at`. Taking the lease is a single `INSERT … ON CONFLICT DO UPDATE … WHERE` the row is the caller's or has expired, so concurrent servers see one outcome. |
| `milau_jobs_lease_idx` | `milau_jobs (lease_expires_at, id)` for jobs with a lease: finds orphaned jobs. |
| `milau_jobs_retention_idx` | `milau_jobs (state, updated_at)` for `SUCCEEDED`, `FAILED` and `DELETED` jobs: finds jobs to purge. A purge deletes them in batches, skipping rows another transaction has locked. |

Version 3 adds [recurring jobs](scheduling.md):

| Object | Holds |
|---|---|
| `milau_recurring_jobs` | One row per recurring job: its `id`, the schedule's text and `zone` (null for an interval), the run template (`type`, `queue`, `name`, `args`, `labels`, `metadata`, `max_retries`), `missed_run_policy`, `next_run_at`, `created_at`, `updated_at` and `version`. Indexed on `(next_run_at, id)` to find due ones. |
| `milau_recurring_runs` | One row per run: `recurring_job_id`, `slot` and `job_id`. Its primary key `(recurring_job_id, slot)` is what keeps a slot to one run. Rows go when their recurring job or their job is deleted. |

Version 4 adds [job logs and progress](job-logs.md):

| Object | Holds |
|---|---|
| `milau_job_output` | One row per job that logged or reported progress: `job_id`, `last_log_sequence`, and `progress_attempt`, `progress_done`, `progress_total` and `progress_at`. It is apart from `milau_jobs`, so logging never rewrites the job's row. |
| `milau_job_logs` | One row per line kept: `job_id`, `sequence`, `attempt`, `logged_at`, `level` and `message`, with the primary key `(job_id, sequence)`. |

Rows of both go when their job is deleted.

## How claims and writes work

- **Claim.** In one transaction, select the queue's jobs with `ready_at <= now`, ordered by `ready_at, id`, with `FOR UPDATE SKIP LOCKED`; move each with `Job.claim`; update them; commit. Rows that another claim has locked are skipped, not waited for, so concurrent claimers on any number of nodes never take the same job and never block each other. The row locks last only for the claim's transaction. Afterwards the lease keeps the job from other claimers, because its `ready_at` is the lease expiry.
- **Every other write** reads the job, applies the move to it, and updates the row `where id = ? and version = ?`. A writer that raced it changes the version, so the update matches no row and the write fails with `JobVersionConflictException` instead of overwriting.
- **Bulk create.** `createAll` inserts multi-row `INSERT … ON CONFLICT (id) DO NOTHING RETURNING id` statements of up to 500 jobs, in one transaction. A missing id in the result means it was taken: the transaction rolls back and nothing is stored.
- **Recurring runs.** In one transaction, lock the recurring job's row, check its version, insert each slot into `milau_recurring_runs` with `ON CONFLICT DO NOTHING` (a conflict means the slot has its run: roll back), insert the runs' jobs, and move `next_run_at`.
- **Logs.** In one transaction, raise `last_log_sequence`, which locks the job's row in `milau_job_output` so concurrent writers number their lines one after the other; insert the lines; and delete those beyond the latest 1000.
- **Virtual threads.** The provider holds no Java lock across a JDBC call, so blocking on the database never pins a virtual thread's carrier. The concurrency tests claim from hundreds of virtual threads over several connection pools.

## Creating jobs in your own transaction

`transactional(Connection)` returns a `JobStorage` that runs every operation on your connection, inside your transaction. A job then commits or rolls back with your own writes. This is the transactional outbox pattern: no job for an order that was never saved, and no saved order without its job.

```java
try (Connection connection = dataSource.getConnection()) {
    connection.setAutoCommit(false);
    insertOrder(connection, order);
    new JobClient(storage.transactional(connection)).enqueue(new SendReceipt(order.id()));
    connection.commit();
}
```

- The view never commits, rolls back or closes your connection.
- Creating a job whose id is taken throws `JobAlreadyExistsException` without aborting your transaction. `createAll` runs under a savepoint, so a batch that fails leaves your transaction as it was before the batch.
- A claim inside your transaction keeps its jobs locked until you commit or roll back. On a connection in auto-commit mode, each operation commits on its own, and a claim runs in a short transaction of its own.
- Use the view from one thread at a time, as you would the connection.
