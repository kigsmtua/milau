# Background job server

`BackgroundJobServer` in `milau-core` runs jobs. It claims them from a [storage provider](storage-spi.md), runs their handlers and stores the outcome. Run one or more servers in each application node. They coordinate through storage alone, with no other channel.

```java
JobHandlerRegistry handlers = JobHandlerRegistry.builder()
        .register(SendWelcomeEmail.class, new SendWelcomeEmailHandler(mailer))
        .build();

BackgroundJobServer server = BackgroundJobServer.builder(storage, handlers)
        .queues("default", "emails")
        .workerCount(32)
        .build()
        .start();
// ...
server.close(); // graceful: finishes or hands back the running jobs
```

Every server also runs [lambda jobs](lambda-jobs.md) (type `jvm:method`), which need no handler. `BackgroundJobServer.builder(storage)` makes a server with no handlers, which runs only those.

## Options

| Option | Default | What it does |
|---|---|---|
| `queues(...)` | `default` | The queues the server claims from. |
| `workerCount(int)` | 8 per processor | How many jobs run at once. Each job runs on a virtual thread of its own. |
| `pollInterval(Duration)` | 1 s | How long a queue's poller waits after the queue ran dry. |
| `leaseDuration(Duration)` | 30 s | How long a claim or renewal keeps a job from other servers. The lease is renewed every third of it. |
| `heartbeatInterval(Duration)` | 5 s | How often the server records its heartbeat and takes or keeps the master lease. The master also runs its maintenance this often. |
| `serverTimeout(Duration)` | 4 heartbeats | How long a silent server is kept in the registry. This is also the master lease. |
| `shutdownTimeout(Duration)` | 30 s | How long `close()` waits for running jobs before it interrupts them. |
| `succeededRetention(Duration)` | 36 h | How long SUCCEEDED jobs are kept. FAILED jobs are kept until someone deletes or retries them. |
| `deletedRetention(Duration)` | 36 h | How long DELETED jobs are kept, and can be restored, before they are removed for good. |
| `retryFilter(RetryFilter)` | `RetryFilter.defaults()` | The retry policy. `withoutRetries()` turns retries off. |
| `filter(JobFilter)` | none | Adds a job filter. |
| `jsonMapper(JsonMapper)` | Jackson | Reads a job's args into its request class, and a lambda job's arguments into its method's parameter types. |
| `jobActivator(JobActivator)` | `JobActivator.noArgConstructor()` | Supplies the object a [lambda job](lambda-jobs.md)'s method is called on, such as a bean from an IoC container. |
| `missedRunThreshold(Duration)` | 1 min, or a master takeover if longer | How late a recurring job's slot may be and still get its run. Older slots were missed, and the recurring job's missed-run policy decides about them. It must be longer than a master takeover (`serverTimeout` + `heartbeatInterval` + `pollInterval`); `build()` rejects a shorter one. See [scheduling](scheduling.md#missed-runs). |
| `clock(Clock)` | system UTC | Dates retries and recurring runs. Storage's clock times everything else. |
| `name(String)` | host and pid | The server's name. Its id is the name plus a random suffix, and that id owns every lease the server holds. |

## How a job runs

1. **Claim.** One poller per queue waits for a free worker permit. The pollers share a `Semaphore` with `workerCount` permits. A poller claims as many jobs as it holds permits, up to 100, through the storage's atomic leased claim (`JobStorage.claim`). When the queue has fewer jobs than that, the poller hands back the spare permits and sleeps for `pollInterval`.
2. **Run.** Each claimed job starts on its own virtual thread. The server binds the job's `JobContext` in a `ScopedValue`, runs the filters' `beforeRun`, reads the args into the request class and calls the handler. For a [lambda job](lambda-jobs.md#running-lambda-jobs) it calls the job's method instead, on an object from the `JobActivator`. Code anywhere under the handler can read the context with `JobContext.current()`, and write the job's [log and progress](job-logs.md) through it.
3. **Keep the lease.** While the handler runs, a second virtual thread renews the job's lease every third of `leaseDuration`. When a renewal fails because storage is unreachable, it retries every twentieth of the lease.
4. **Store the outcome.** If the handler returns, the job becomes SUCCEEDED. If it throws, the attempt failed and the filters decide what happens next (see below). What the job logged is stored just before the outcome. The lease renewals and the outcome are written under one lock, each based on the job as the previous write returned it, so they never conflict with each other on the job's version. While storage is unreachable, the outcome write is retried until the lease runs out.

## Leases and ownership

A server treats a job as its own only while its lease is surely valid. It tracks a deadline on the monotonic clock: the time it *sent* the latest successful claim or renewal, plus the lease duration. Storage stamped the lease no earlier than that, so the lease cannot expire before the deadline. The server stops treating a job as its own in two cases:

- **Storage refuses a renewal.** The job was deleted, finished elsewhere, or taken by another claim after its lease expired.
- **A fifth of the lease is left without a successful renewal.** Storage is unreachable. A watchdog thread checks the deadlines.

Either way the server interrupts the handler and records no failure. Another server claims the job once its lease has expired, and runs it as a new attempt. So **a job never runs on two servers at once while its lease is valid**, provided that:

- handlers stop when interrupted (`Thread.sleep`, blocking I/O and `InterruptedException` checks all do);
- the servers' clocks agree to within a fifth of the lease. The PostgreSQL and Redis providers stamp leases with each node's clock.

The guarantee is at-least-once. A job may run again if it was interrupted: by a graceful shutdown, by a crash of its server, or because it ran while its storage was unreachable. Write handlers that can run more than once.

## Failures and retries

On a failed attempt, the server starts from `FailureDecision.fail()` and asks each filter's `onFailure` in turn. The retry filter goes first, then the filters added with `filter(...)`. The last decision is applied:

- `FailureDecision.retryAfter(delay)`: the job moves to SCHEDULED, due after the delay. The history records the reason, for example `retry after attempt 2 failed: java.io.IOException: timeout`.
- `FailureDecision.fail()`: the job moves to FAILED, and the exception is recorded as a `JobFailure` (type, message and stack trace).

`RetryFilter` retries while the failed attempt number is at most the job's `maxRetries`, so a job gets at most `maxRetries + 1` attempts. Attempts lost to a crashed server count toward that cap; runs interrupted by a graceful shutdown do not (see below). The delay after attempt `n` is `min(maxDelay, initialDelay × multiplier^(n-1))`. Jitter then takes a random fraction of up to `jitter` off the delay, so jobs that failed together do not all retry together. The defaults are a 10-second initial delay, a multiplier of 2, a one-hour maximum and a jitter of 0.25:

```java
RetryFilter.exponential(Duration.ofSeconds(1), Duration.ofMinutes(5)).withMultiplier(3).withJitter(0.5)
```

### Crashed attempts

`attempt` counts claims, so an attempt whose server died is counted too. A job that crashes its server on every attempt therefore cannot loop forever. When a job is claimed again after its previous attempt lost its lease, and that previous attempt was its last allowed one (`maxRetries + 1`), the server fails the job without running it. The recorded failure has type `milau.lease-expired`.

A job interrupted by a graceful shutdown is different: the server stopped it, the job did not fail. Its release takes back the attempt its claim counted, so the next claim runs the same attempt number again and later genuine failures still get every retry. Such a job may therefore run more than `maxRetries + 1` times in total, once for each shutdown that interrupted it.

## Job filters

`JobFilter` has three hooks, each with a default that does nothing:

| Hook | When | If it throws |
|---|---|---|
| `beforeRun(job)` | Before the handler, with the context bound | The attempt fails without running the handler |
| `afterRun(job, failure)` | After the handler, before the outcome is stored; `failure` is `null` on success | Logged; the outcome stands |
| `onFailure(job, failure, decision)` | When an attempt failed | Logged; the decision stands |

## Servers and the master

Every `heartbeatInterval`, each server:

- records a heartbeat in storage (`JobStorage.heartbeat`), which announces its id, name, queues and worker count;
- tries to take or keep the master lease (`JobStorage.acquireMaster`). At most one server holds a valid master lease at any time. A master that stops is replaced once its lease (`serverTimeout`) expires, or at once if it shut down cleanly.

When it starts, every server registers the recurring jobs its handlers declare with `@Recurring`, and those added with `Builder.recurringJobs`, or with `addRecurringJobs` before `start` (`RecurringJobStorage.saveRecurringJob`). If storage is unreachable, it keeps trying while it runs. A server that declares recurring jobs needs a storage that implements `RecurringJobStorage`, and no two of its recurring jobs may share an id.

The master then runs maintenance:

- **Forget silent servers:** servers with no heartbeat for `serverTimeout`.
- **Recover orphaned jobs:** PROCESSING jobs whose lease expired (`JobStorage.findExpiredLeases`). Each goes back to ENQUEUED with the reason `lease expired: attempt N on server S stopped before it finished`. A job that crashed on its last allowed attempt goes to FAILED with type `milau.lease-expired`. Claims also retake expired leases directly, so recovery mainly records what happened and stops crash loops.
- **Recurring jobs:** every `pollInterval`, make the runs of due [recurring jobs](scheduling.md), exactly once per slot.
- **Retention:** delete SUCCEEDED jobs older than `succeededRetention` and DELETED jobs older than `deletedRetention` for good (`JobStorage.purge`). FAILED jobs are kept.

## Pausing

`server.pause()` stops a server from claiming jobs until `server.resume()`: to drain a node before maintenance, or to take load off a struggling database. Running jobs go on, and a claim already under way may still start a few. The server keeps its heartbeat and, if it is the master, its maintenance and scheduling, so recurring jobs still get their runs and other servers run them. `isPaused()` tells whether it is paused.

A pause belongs to one server object and is not stored: other servers go on claiming, and a restarted application starts unpaused. A server paused before `start()` starts paused.

## Watching a server

`state()`, `isMaster()`, `runningJobCount()` and `statistics()` (jobs succeeded, retried and failed since the server was created) describe a server in code. To see them from outside, use [metrics](metrics.md), [JMX](jmx.md) or the [dashboard](dashboard.md); [tracing](tracing.md) follows single jobs.

## Graceful shutdown

`close()`:

1. stops claiming;
2. waits up to `shutdownTimeout` for the running jobs to finish, still renewing their leases;
3. interrupts the jobs that are still running. If a handler stops, the job is released (`JobStorage.release`): it goes back to ENQUEUED (`server … shut down`) without using up an attempt, so another server picks it up at once. If it ignores the interrupt for 5 more seconds, its lease is left to expire;
4. gives up the master lease and removes the server from the registry.

A `close()` called while another thread is closing the server waits until that shutdown is complete, so storage closed after it never closes under a running shutdown. On a server already closed, or never started, `close()` returns at once.

## Modern Java

The server uses Java 25 features that are final, never preview ones:

- **Virtual threads** for every job, lease keeper, poller, the heartbeat and the storing of job logs. Blocking JDBC calls are cheap, and `synchronized` no longer pins a carrier thread (JEP 491).
- **`ScopedValue`** (final in Java 25, JEP 506) for `JobContext.current()`.
- **The class-file API** (`java.lang.classfile`, final in Java 24, JEP 484) to read [lambda jobs](lambda-jobs.md) from their bytecode, and `MethodHandle`s to call their methods.
- **`ClassValue`** to cache what is learnt per class: lambda bytecode reads, and the default activator's constructors.
- **`Semaphore`** for the concurrency limit, and `ReentrantLock` and `CountDownLatch` for coordination.

Structured concurrency (`StructuredTaskScope`) is still a preview API in Java 25, so the server uses an `ExecutorService` per kind of task (`Executors.newThreadPerTaskExecutor` over a virtual-thread factory) instead.

## Chaos tests

The roadmap's P1 exit criterion is that no job is lost, and no job runs on two servers at once while its lease is valid, when workers are killed mid-job, several servers run concurrently and storage restarts. Three chaos suites test it. All are tagged `chaos`: `./gradlew test` leaves them out, and `./gradlew chaosTest` runs them. CI runs them on JDK 25.

- **`PostgresChaosTest`** (`milau-storage-postgres`) starts four worker JVMs on one PostgreSQL in a container. Jobs keep arriving, and most run longer than a lease. The test kills a worker with `kill -9` five times, starting a replacement each time, and stops and restarts PostgreSQL once for longer than a lease. Afterwards it requires every job to be SUCCEEDED. It then reads the workers' journals and checks that no two attempts of one job overlapped in time. Each journal is a file in which every attempt records its start, its progress every 25 ms, and its end.
- **`RedisChaosTest`** (`milau-storage-redis`) runs the same scenario and checks on Redis, with the append-only file on. Instead of stopping Redis, it kills it with SIGKILL, and Redis reloads every job from its append-only file when it starts again (see [Redis storage](storage-redis.md)).
- **`InMemoryChaosTest`** (`milau-core`) runs the same checks with every server in one JVM. A killed server is cut off from storage and its handlers freeze. Half the servers are cut off twice while the others keep claiming, and storage is taken away from every server once.

The overlap check is stricter than the guarantee: it fails on any overlap, even after a lease expired. The in-memory suite was also run against a server with its lease watchdog disabled, and it caught the double runs.
