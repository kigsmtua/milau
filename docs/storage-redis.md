# Redis storage

`milau-storage-redis` keeps jobs in Redis 7 or later. `RedisJobStorage` implements the [storage SPI](storage-spi.md), recurring jobs included, and passes the full conformance suite on Redis 7 and 8.

```java
var pool = new ConnectionPoolConfig();
pool.setMaxWait(Duration.ofSeconds(5));   // never wait forever for a connection; see below
RedisClient redis = RedisClient.builder() // Jedis, with its connection pool
        .hostAndPort("localhost", 6379)
        .poolConfig(pool)
        .build();

RedisJobStorage storage = RedisJobStorage.builder(redis)
        .keyPrefix("milau")       // default: milau
        .build();                 // checks Redis answers; warns about risky settings

JobClient client = new JobClient(storage);
client.enqueue(new SendWelcomeEmail(42));
```

The module depends on `milau-core` and [Jedis](https://github.com/redis/jedis). The builder takes any Jedis `UnifiedJedis`, normally a `RedisClient`. Size its connection pool for your servers' workers. The provider never closes the client.

## Connection pool: give it a finite `maxWait`

Jedis's pool is Apache Commons Pool, whose `maxWait` defaults to waiting forever. With that default, a thread that wants a connection while another thread is opening one busy-spins instead of parking. Milau runs storage calls on virtual threads, and the spinning threads can occupy every carrier thread, so the threads opening connections never run again and the whole node stalls. This shows on machines with few CPUs and more workers than pool connections. Set a finite `maxWait`, as above: a call that cannot get a connection in time then fails with a `JobStorageException` instead of hanging.

`build()` logs a warning when it is given a `RedisClient`, `RedisSentinelClient` or `RedisClusterClient` with a pool that waits forever. Give the Sentinel and Cluster clients' `poolConfig` a finite `maxWait` too.

## Durability: configure Redis for it

PostgreSQL keeps a committed job on disk. Redis keeps it in memory, and on disk only as its configuration says. **Milau is only as durable as your Redis.** Run Redis with:

| Setting | Why |
|---|---|
| `appendonly yes` | Turns on the append-only file (AOF), which logs every write so a restarted Redis reloads it. Without it, Redis keeps only its periodic RDB snapshots, and every job written since the last one is lost when Redis stops. |
| `appendfsync always` | Redis syncs the AOF to disk before it acknowledges a write, so no acknowledged write is lost, even if the machine loses power. This is the setting that matches PostgreSQL's guarantee, and the one the chaos test uses. |
| `appendfsync everysec` (the Redis default) | Faster. A crash of the Redis process alone loses nothing, because the writes are already in the operating system's buffers. A crash of the machine can lose about the last second of writes. |
| `maxmemory-policy noeviction` (the Redis default) | Redis refuses writes when it is full rather than evicting keys. Any other policy can silently delete jobs and the indexes that find them. |

`build()` reads `INFO` and logs a warning if the AOF is off or an eviction policy is set. Hosted Redis services that hide `INFO` are not checked.

What the last second of writes means for jobs, if it is lost:

- **A lost create** loses the job: `enqueue` returned its id, but the job is gone.
- **A lost completion** puts the job back in `PROCESSING`. Its lease expires and the job runs again. Delivery is at-least-once anyway.
- **A lost claim**, or any other lost write, puts the job back in the state and version it had before. Another server may claim it while the first is still running it. Because the lost version number is then issued again, the version check cannot be relied on to stop the first server, so the job can run on two servers at once.

**Replication and failover.** Redis replicates asynchronously, and Milau does not wait for replicas. When a replica is promoted after the primary fails, it may lack the primary's last writes, with the same effects as above. **Memory.** Every job stays in memory until it is purged. The master server purges `SUCCEEDED` and `DELETED` jobs after their retention periods (see [background job server](background-job-server.md)), but `FAILED` jobs stay until you purge them. Size Redis for your retention.

## Builder options

| Option | Default | What it does |
|---|---|---|
| `keyPrefix(String)` | `milau` | Every key starts with `{prefix}:`. Storages with different prefixes share a Redis database without seeing each other's jobs. 1 to 64 letters, digits, `.`, `_`, `:` or `-`. |
| `clock(Clock)` | system UTC | Stamps every state change and judges due times and lease expiry. Run every node with a synchronized clock. |
| `jsonMapper(JsonMapper)` | `JacksonJsonMapper` | Writes and reads the stored history, labels and metadata. |

There is no schema to migrate: the keys are created as jobs are stored.

## Keys

The braces make the prefix a hash tag, so all of a storage's keys are in one hash slot and one Lua script may touch any of them. On Redis Cluster, a storage therefore lives on one shard. Milau is tested on standalone Redis.

| Key | Type | Holds |
|---|---|---|
| `{milau}:job:<id>` | hash | One job. The [job descriptor](job-descriptor.md)'s fields (`type`, `queue`, `name`, `args` as written, `labels` and `metadata` as JSON, `max_retries`, `created_at`); `state`, `version`, `attempt`; `lease_owner` and `lease_expires_at` while `PROCESSING`; `history`, every state change as JSON, the same as in PostgreSQL; `ready_at` and `updated_at` in epoch microseconds; `run_of` and `run_slot` for the run of a recurring job; `log_sequence`, the number of the last [log](job-logs.md) line, and `progress_attempt`, `progress_done`, `progress_total` and `progress_at`. |
| `{milau}:job-log:<id>` | list | The latest 1000 lines of a job's log, each as JSON. Purging the job removes it. |
| `{milau}:state:<STATE>` | sorted set | The jobs in a state, all scored 0, so they sort by id, which is creation order. Pages by state come from here, and `ZCARD` gives the total. |
| `{milau}:ready:<queue>` | sorted set | A queue's claimable jobs, scored by when they become claimable: an `ENQUEUED` job's enqueue time, a `SCHEDULED` job's due time, a `PROCESSING` job's lease expiry. |
| `{milau}:leases` | sorted set | `PROCESSING` jobs, scored by lease expiry: finds orphaned jobs. |
| `{milau}:ended:<STATE>` | sorted set | `SUCCEEDED`, `FAILED` and `DELETED` jobs, scored by when they got there: finds jobs to purge. |
| `{milau}:server:<id>`, `{milau}:servers` | hash, sorted set | One server's announcement and heartbeat times, and every server by last heartbeat. |
| `{milau}:master` | hash | The master lease: `owner` and `expires_at`. |
| `{milau}:recurring-job:<id>` | hash | One [recurring job](scheduling.md): its schedule, run template, missed run policy, `next_run_at`, `created_at`, `updated_at` and `version`. |
| `{milau}:recurring`, `{milau}:recurring-due` | sorted sets | The recurring jobs by id, and by next run. |
| `{milau}:recurring-runs:<id>` | hash | The slots of a recurring job that have a run, each with the run's job id. It is what keeps a slot to one run. Purging a run's job removes its slot. Deleting the recurring job removes the hash and keeps the jobs. |

Times are epoch microseconds, the precision Milau keeps every time at. They are exact as sorted-set scores.

## How claims and writes work

Every change that touches more than one key is one Lua script, which Redis runs atomically. The scripts ship in the module under `io/github/kigsmtua/milau/storage/redis/lua/`. They run with `EVALSHA`. When Redis has not cached one, as after a restart, the provider sends it once with `EVAL`. The state machine stays in Java: a script never decides a state move, it only checks a version and updates the indexes.

- **Claim.** Two scripts. The first takes up to `limit` jobs from the queue's ready set whose score is at or before now, earliest first, ties broken by id. It moves each one's score to the end of the new lease, which reserves it: no other claim sees it until then. The provider then applies `Job.claim` to each job and writes them all with the second script, each guarded by its version. A job that another writer changed in between, such as a delete, is left out. If the claimer dies between the two scripts, its reserved jobs stay in their old state and become claimable when the lease would have ended, as an expired lease would. A job that cannot be read is logged and skipped, so it never stops its queue.
- **Every other write** reads the job, applies the move to it, and runs a script that writes it only if it is still at the version read. Otherwise it fails with `JobVersionConflictException`. The script also moves the job between the indexes of its old and new state.
- **Bulk create.** `createAll` stores up to 500 jobs in one script, which first checks that no id is taken. A larger batch is stored in steps of 500 as *staged* jobs: hashes that no claim or query sees and that expire after 24 hours. One last script then indexes them all at once. If a step finds a taken id, the batch's staged jobs are removed, so nothing of it is ever seen.
- **Recurring runs.** One script checks the recurring job's version, skips any slot that already has a run in `recurring-runs`, stores the other runs' jobs, records their slots and moves the next run.
- **Logs.** One script checks that the job exists, raises its `log_sequence`, appends the lines and trims the list to the latest 1000. A line's number follows from its place in the list. Neither logs nor progress touch the job's `version`.
- **Master lease.** One script takes the lease only when there is no master, the caller is the master already, or the lease has expired.
- **Virtual threads.** Jedis's calls block on a socket, which parks a virtual thread rather than pinning its carrier. No Java lock is held across a call. The concurrency tests claim from hundreds of virtual threads over several clients.

## Why Jedis

Milau's storage SPI is synchronous, and its servers run every job and every storage call on a virtual thread. On Java 25 a blocking call costs a virtual thread almost nothing, so a blocking client is the simplest one that scales. Jedis is that client: a small library with a blocking API and a connection pool. Lettuce's asynchronous and reactive APIs, and its Netty stack, would add dependencies and buy nothing here.

## Chaos test

`RedisChaosTest` runs the [server chaos suite](background-job-server.md#chaos-tests) on Redis. Four worker JVMs run one queue on Redis 7 in a container with `appendonly yes` and `appendfsync always`. Five times, a worker is killed with `kill -9` and replaced. Once, Redis itself is killed with SIGKILL, kept down for longer than a lease, and started again from its AOF. Afterwards every job must have succeeded, and the workers' journals must show that no job ran in two places at once.
