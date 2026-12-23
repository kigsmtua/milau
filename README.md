# Milau
[![CI](https://github.com/kigsmtua/milau/actions/workflows/ci.yml/badge.svg)](https://github.com/kigsmtua/milau/actions/workflows/ci.yml) [![License: Apache-2.0](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](https://github.com/kigsmtua/milau/blob/master/LICENSE)

> A distributed background job library for the JVM. Named after the famous milau bridge (yes architecture fascinates me).

## Milau 1.0 (in progress)

Milau's core is being rewritten from scratch as 1.0. Nothing is released yet. `milau-core` now has the job model, the client API, lambda jobs, the storage SPI, an in-memory provider, the background job server that runs jobs, and recurring jobs. `milau-storage-postgres` keeps jobs in PostgreSQL, and `milau-storage-redis` in Redis. `milau-dashboard` is a web dashboard for them, and `milau-spring-boot-starter` configures it all in a Spring Boot 3.5 or 4 application.

```java
@JobType("email.send-welcome")
record SendWelcomeEmail(long userId) implements JobRequest {}

InMemoryJobStorage storage = new InMemoryJobStorage(); // or PostgresJobStorage, RedisJobStorage
JobClient client = new JobClient(storage);
JobId now = client.enqueue(new SendWelcomeEmail(42));
JobId later = client.schedule(Instant.parse("2027-01-01T09:00:00Z"), new SendWelcomeEmail(43),
        JobOptions.defaults().withQueue("emails").withLabels("onboarding").withMaxRetries(3));

RecurringJobClient recurring = new RecurringJobClient(storage);
recurring.createOrUpdate("welcome.digest", Schedule.cron("0 9 * * MON", ZoneId.of("Africa/Nairobi")),
        new SendWelcomeEmail(0));

JobHandlerRegistry handlers = JobHandlerRegistry.builder()
        .register(SendWelcomeEmail.class, (request, context) -> mailer.sendWelcome(request.userId()))
        .build();
try (BackgroundJobServer server = BackgroundJobServer.builder(storage, handlers)
        .queues("default", "emails")
        .build()
        .start()) {
    // jobs run on virtual threads until the server is closed
}
```

Or write a job as one method call, with no request class or handler:

```java
client.enqueue(() -> mailer.sendWelcome(userId, "en-GB"));
client.<Mailer>enqueue(m -> m.sendWelcome(userId, "en-GB")); // the server resolves the Mailer
try (BackgroundJobServer server = BackgroundJobServer.builder(storage)
        .jobActivator(type -> applicationContext.getBean(type))
        .build()
        .start()) { ... }
```

- **Jobs** are immutable records with a UUIDv7 id, a logical type (never a class name), JSON args, labels, metadata and an attempt count. Their portable part is a versioned, language-neutral JSON [job descriptor](docs/job-descriptor.md), so SDKs in other languages can follow.
- **Lambda jobs:** `client.enqueue(() -> mailer.sendWelcome(userId))`, or `client.<Mailer>enqueue(m -> m.sendWelcome(userId))` for a service the server resolves; Kotlin lambdas too. Milau reads the lambda's bytecode with the class-file API when the job is created and stores the call as data: the method, its parameter types and the arguments as JSON, in a job of type `jvm:method`. A server gets the object to call from a pluggable `JobActivator`, such as an IoC container's bean lookup. A lambda that is not one method call with captured, constant or field arguments is rejected when the job is created, with a message that says why ([lambda jobs](docs/lambda-jobs.md)).
- **States:** `SCHEDULED`, `ENQUEUED`, `PROCESSING`, `SUCCEEDED`, `FAILED`, `DELETED`, with an explicit [transition table](docs/job-states.md) and a timestamped history.
- **Storage SPI:** leased atomic claims, heartbeats and optimistic versioning on every write, plus the server registry and master lease. Each provider must pass the conformance suite in `milau-test-fixtures` ([storage SPI](docs/storage-spi.md)).
- **Background job server:** each job runs on a virtual thread, under a worker limit. The server claims with leases and renews them while the job runs. Failed jobs are retried with exponential back-off and jitter up to the job's `maxRetries`, then FAILED with the error recorded. Job filters hook into every job, and handlers can read `JobContext.current()` (a `ScopedValue`). One master, elected through storage, recovers orphaned jobs and deletes old SUCCEEDED and DELETED jobs. Shutdown is graceful. Delivery is at-least-once, and no job runs on two servers at once while its lease is valid. Chaos tests check that while worker JVMs are killed with `kill -9` and PostgreSQL or Redis restarts ([background job server](docs/background-job-server.md)).
- **Logs and progress:** a running job writes its own log through an SLF4J logger, `context.logger()`, and reports `context.progress(done, total)`. Every storage provider keeps both, up to 1000 lines a job, and the dashboard shows them live ([job logs and progress](docs/job-logs.md)).
- **Scheduling:** recurring jobs on cron schedules (5 or 6 fields, with `L`, `W` and `#`) or fixed intervals, in any time zone, with defined daylight saving time behaviour. Create, update, trigger and delete them by a stable id, or declare them with `@Recurring` on a handler. The master server makes each slot's run exactly once across servers, and a per-job policy decides what happens to runs missed while no server was up. `JobClient.enqueueAll` stores many jobs in one call. A language-neutral cron conformance corpus pins the behaviour ([scheduling](docs/scheduling.md)).
- **Dashboard:** `MilauDashboard.builder(storage).basicAuth("admin", password).build().start()` serves a web UI on port 8000: live counts of the jobs in each state, jobs by state page by page, each job's progress, log, state history and failure, live while it runs, requeue (retry) and delete one job or many, recurring jobs (trigger, delete) and servers. It runs on the JDK's HTTP server with virtual threads, has a versioned JSON REST API with server-sent events for live updates, basic authentication and a read-only mode, and listens on localhost only unless told otherwise ([dashboard](docs/dashboard.md)).
- **Spring Boot:** `milau-spring-boot-starter` auto-configures the clients, the storage (PostgreSQL for a `DataSource`, Redis for a Jedis client or a Spring Data Redis connection, otherwise in memory with a warning), and a background job server. The server starts and stops gracefully with the application, runs `JobHandler` beans, calls lambda jobs on beans and registers `@Recurring` handlers and bean methods. It also adds a `milau` health indicator and Micrometer metrics, and takes `milau.*` properties with IDE metadata. It works on Spring Boot 4 and 3.5, and its tests run on both. The [sample application](milau-spring-boot-sample) shows it on PostgreSQL ([Spring Boot](docs/spring-boot.md)).
- **Java 25 or later.** The modules compile for Java 25, the latest LTS, and CI tests them on Java 25 and on the newest GA JDK.
- **Modules:** `milau-core`, `milau-storage-postgres`, `milau-storage-redis`, `milau-dashboard`, `milau-spring-boot-starter` and `milau-test-fixtures`, plus `milau-spring-boot-sample`, a sample application that is not published.
- **Storage:** a storage SPI from day one, with PostgreSQL first and Redis second. The [PostgreSQL provider](docs/storage-postgres.md) supports PostgreSQL 16 or later, applies its own schema migrations, claims with `FOR UPDATE SKIP LOCKED`, and can create jobs inside your own database transaction. The [Redis provider](docs/storage-redis.md) supports Redis 7 or later, with every multi-key change in one atomic Lua script and claims that reserve jobs from a sorted set for the length of their lease; its [durability section](docs/storage-redis.md#durability-configure-redis-for-it) says how to configure Redis so jobs survive a restart.
- **Coordinates:** a single `milauGroup` Gradle property sets the groupId, with lowercase artifactIds. `io.github.kigsmtua` is a placeholder until the organisation domain is decided, so nothing is published to Maven Central yet.
- **License:** Apache-2.0.

### Building

```sh
./gradlew build
```

Gradle downloads a JDK 25 toolchain if none is installed. The storage tests start PostgreSQL and Redis with [Testcontainers](https://testcontainers.com/), so Docker must be running; they never use a database or Redis server on your machine.

The chaos tests take a few minutes and are not part of `build`. Run them with:

```sh
./gradlew chaosTest
```

## Milau 0.1 (superseded)

> **Superseded by 1.0.** The 0.1 code is no longer in the build; it remains in git history and at the `v0.1.0` tag, which was released under the MIT License. The notes below describe that prototype only.

> A distributed task queue supporting priorities and time based exection based on redis.
> The worker only supports one queue and uses Traditional threads based on CPU count.

Know how the 0.1 code behaves:
> - Jobs can be lost. A job is acknowledged before it runs, so a crash mid-job loses it.
> - There are no retries. A job that fails is gone after one attempt.
> - Run only one worker per queue. Several workers on the same queue run the same jobs repeatedly.

**Features (0.1)**
> 1. Jobs are executed at only a specified time in future.
> 2. Each job has 3 queues associated with it
> 3. Redis is the only supported backend

**Installation (0.1)**

Maven central

```xml
<dependency>
  <groupId>io.github.kigsmtua</groupId>
  <artifactId>Milau</artifactId>
  <version>0.1.0</version>
</dependency>
```

**How To Use (0.1)**

```java

@Task(
   queueName = "my-task-queue"
)
Class MyJob implements Runnable {

   private String name;

   public String getName() {
     return this.name;
   }
   public void setName(String name) {
     this.name = name;
   }
   public void run () {
       try {
            /// Sleep for some time to simulate execution
            Thread.sleep(1);
        } catch (InterruptedException e) {
      }
   }
}

Config config = new Config.ConfigBuilder("127.0.0.1", 6379).build();

Map<String , Object> jopProperties = new HashMap<>();
jopProperties.put("name", "johnDoe");

Client client = new Client(config);
client.enqueue(null,  MyJob.class, jopProperties, 0);

Worker worker = new Worker(config, queue);
Thread workerThread = new Thread(worker);
workerThread.start();

```

## Contributing
Please read [CONTRIBUTING.md](https://github.com/kigsmtua/milau/blob/master/CONTRIBUTING.md) and [CODE_OF_CONDUCT.md](https://github.com/kigsmtua/milau/blob/master/CODE_OF_CONDUCT.md)
Contributions are very welcome(the more the merrier)

## Versioning
We use [SemVer](https://semver.org/) for versioning. All releases are taggged please checkout a particular tag if testing as all code goes into master

## License
Milau is licensed under the [Apache License, Version 2.0](LICENSE). Copyright 2018-2026 John Kiragu.
