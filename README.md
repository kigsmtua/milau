# Milau

[![CI](https://github.com/kigsmtua/milau/actions/workflows/ci.yml/badge.svg)](https://github.com/kigsmtua/milau/actions/workflows/ci.yml) [![License: Apache-2.0](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)

<!-- The docs site (docs/index.md) includes the parts between these markers. -->
<!-- --8<-- [start:intro] -->
Milau is a distributed background job library for the JVM. Your application creates jobs, Milau keeps them in PostgreSQL, Redis or memory, and background job servers inside your own processes run them on virtual threads. It is named after the Millau viaduct in France, because architecture fascinates me.

- **Run work now, later or on a schedule**, with cron expressions or fixed intervals in any time zone.
- **Write a job as one method call**, `jobs.enqueue(() -> mailer.sendWelcome(userId))`, or as a typed request with a handler.
- **Survive failures.** Failed jobs are retried with exponential back-off, and jobs of a crashed server are picked up by another.
- **See what is happening** in a web dashboard with live counts, job logs and progress.
- **Drop it into Spring Boot** with a starter for Spring Boot 4 and 3.5.
<!-- --8<-- [end:intro] -->

![The dashboard overview: live counts per state, a chart of enqueued and processing jobs, servers and the next recurring runs](docs/images/dashboard-overview.webp)

## Requirements

<!-- --8<-- [start:requirements] -->
- Java 25 or later
- For durable storage, PostgreSQL 16 or later, or Redis 7 or later
<!-- --8<-- [end:requirements] -->

## Installation

<!-- --8<-- [start:installation] -->
> **Not yet published.** Milau 1.0 is not on Maven Central yet.

Until then, clone this repository next to your project and include its build in your `settings.gradle.kts`. Gradle then builds Milau from source wherever you use the coordinates below.

```kotlin
includeBuild("../milau")
```

Add `milau-core`, plus the modules you need:

```kotlin
dependencies {
    implementation("io.github.kigsmtua:milau-core:1.0.0-SNAPSHOT")
    implementation("io.github.kigsmtua:milau-storage-postgres:1.0.0-SNAPSHOT") // or milau-storage-redis
    implementation("io.github.kigsmtua:milau-dashboard:1.0.0-SNAPSHOT")
}
```

| Module | What it is |
|---|---|
| `milau-core` | The job model, clients, background job server, storage SPI and in-memory storage |
| `milau-storage-postgres` | Storage in PostgreSQL |
| `milau-storage-redis` | Storage in Redis |
| `milau-dashboard` | The web dashboard and its REST API |
| `milau-micrometer` | Micrometer metrics for jobs, servers and storage |
| `milau-opentelemetry` | OpenTelemetry tracing: a span per job run, in the trace that created the job |
| `milau-spring-boot-starter` | Auto-configuration for Spring Boot 4 and 3.5 |
| `milau-test-fixtures` | The conformance suite for writing your own storage provider |
<!-- --8<-- [end:installation] -->

[`milau-spring-boot-sample`](milau-spring-boot-sample) is a sample application, not a library.

## Quickstart

<!-- --8<-- [start:quickstart] -->
This program needs `milau-core` and `milau-dashboard`. It keeps jobs in memory, so there is nothing else to set up.

```java
import io.github.kigsmtua.milau.core.client.JobClient;
import io.github.kigsmtua.milau.core.client.JobHandlerRegistry;
import io.github.kigsmtua.milau.core.client.JobRequest;
import io.github.kigsmtua.milau.core.client.JobType;
import io.github.kigsmtua.milau.core.client.RecurringJobClient;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import io.github.kigsmtua.milau.core.server.BackgroundJobServer;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import io.github.kigsmtua.milau.dashboard.MilauDashboard;
import java.time.Instant;

public class Quickstart {

    @JobType("email.send-welcome")
    record SendWelcomeEmail(long userId) implements JobRequest {}

    public static void main(String[] args) throws Exception {
        var storage = new InMemoryJobStorage();

        // What to do for each type of job
        var handlers = JobHandlerRegistry.builder()
                .register(SendWelcomeEmail.class, (request, context) ->
                        System.out.println("Welcome, user " + request.userId()))
                .build();

        // Runs the jobs, and shows them on http://localhost:8000
        try (var server = BackgroundJobServer.builder(storage, handlers).build().start();
                var dashboard = MilauDashboard.builder(storage).build().start()) {

            var jobs = new JobClient(storage);
            jobs.enqueue(new SendWelcomeEmail(42));                                // now
            jobs.schedule(Instant.now().plusSeconds(10), new SendWelcomeEmail(43)); // later

            var recurring = new RecurringJobClient(storage);
            recurring.createOrUpdate("welcome.every-minute",                       // on a schedule
                    Schedule.cron("* * * * *"), new SendWelcomeEmail(44));

            System.out.println("Dashboard on " + dashboard.uri() + ", press Enter to stop");
            System.in.read();
        }
    }
}
```

Jobs are delivered **at least once**: one that is interrupted by a crash or a shutdown runs again, so write jobs that can safely run twice.
<!-- --8<-- [end:quickstart] -->

### Lambda jobs

A job can also be a single method call, with no request class or handler:

```java
jobs.enqueue(() -> mailer.sendWelcome(userId, "en-GB"));
jobs.<Mailer>enqueue(m -> m.sendWelcome(userId, "en-GB")); // when you have no Mailer at hand
```

Milau stores the method and its arguments, not the `mailer` object. When the job runs, the server gets a `Mailer` from its `JobActivator`, such as your IoC container. [Lambda jobs](docs/lambda-jobs.md) lists what a lambda may contain.

### Durable storage

Swap the in-memory storage for a durable one and the rest of the code stays the same. PostgreSQL takes any `DataSource` and creates its own tables:

```java
var storage = PostgresJobStorage.builder(dataSource).build();
```

It can also [create jobs inside your own transaction](docs/storage-postgres.md#creating-jobs-in-your-own-transaction). Redis takes a Jedis client:

```java
var storage = RedisJobStorage.builder(redis).build();
```

With Redis, jobs are only as durable as your Redis configuration, so read [how to configure it](docs/storage-redis.md#durability-configure-redis-for-it) first.

### Logs and progress

A handler can write to its job's log and report progress. Both appear on the dashboard while the job runs:

```java
context.logger().info("Importing {} rows", rows.size());
context.progress(done, rows.size());
```

### Dashboard

The dashboard listens on localhost only, without a password, unless you say otherwise. Set one before you expose it:

```java
MilauDashboard.builder(storage)
        .host("0.0.0.0")
        .basicAuth("admin", System.getenv("MILAU_DASHBOARD_PASSWORD"))
        .build()
        .start();
```

To try it with demo jobs, run `./gradlew :milau-dashboard:demo` and open http://localhost:8000.

### Spring Boot

Add `milau-spring-boot-starter` and a storage module. The starter uses your application's `DataSource` or Redis connection, runs a background job server with the application, and provides the clients as beans:

```java
@RestController
class SignupController {
    private final JobClient jobs;
    private final WelcomeMailer mailer;

    SignupController(JobClient jobs, WelcomeMailer mailer) {
        this.jobs = jobs;
        this.mailer = mailer;
    }

    @PostMapping("/users/{userId}/welcome")
    void welcome(@PathVariable("userId") long userId) {
        jobs.enqueue(() -> mailer.sendWelcome(userId)); // runs later, on the WelcomeMailer bean
    }
}

@Component
class SignupReport {
    @Recurring(id = "signups.daily-report", cron = "55 23 * * *")
    public void reportToday() { /* ... */ }
}
```

It also adds a health indicator, Micrometer metrics and `milau.*` properties. It does not start the dashboard; define that as a bean of your own. To run the sample application against PostgreSQL in a container, use `./gradlew :milau-spring-boot-sample:bootTestRun`.

## Documentation

**Using Milau**

- [Background job server](docs/background-job-server.md): options, retries, filters, delivery guarantees and shutdown
- [Scheduling](docs/scheduling.md): recurring jobs, the cron dialect, daylight saving time and missed runs
- [Lambda jobs](docs/lambda-jobs.md): what a lambda may contain, arguments and `JobActivator`
- [Job logs and progress](docs/job-logs.md)
- [Dashboard](docs/dashboard.md): options, security and the REST API
- [Metrics](docs/metrics.md): job rates, processing time, queue latency and storage calls, with Micrometer
- [Tracing](docs/tracing.md): follow a request into the jobs it creates, with OpenTelemetry
- [JMX](docs/jmx.md): watch and pause servers from JConsole and other JMX clients
- [Spring Boot](docs/spring-boot.md): beans, properties, health and metrics

**Storage**

- [PostgreSQL](docs/storage-postgres.md): options, migrations and transactional job creation
- [Redis](docs/storage-redis.md): options, durability and connection pool settings

**Reference**

- [Benchmarks](docs/benchmarks.md): enqueue throughput, processing throughput and latency on each storage
- [Job states](docs/job-states.md): the states and the moves between them
- [Job descriptor](docs/job-descriptor.md): the language-neutral JSON form of a job
- [Storage SPI](docs/storage-spi.md): the contract for writing a storage provider

## Building and testing

```sh
./gradlew build
```

This compiles every module and runs the tests. You need a JDK (17 or later) to start Gradle; it downloads JDK 25 for compiling if that one is missing. Docker must be running, because the storage tests start PostgreSQL and Redis with [Testcontainers](https://testcontainers.com/).

The chaos tests kill job servers mid-job and restart the databases. They take a few minutes, so they run separately:

```sh
./gradlew chaosTest
```

The [benchmarks](docs/benchmarks.md) are not part of the build either. They also need Docker:

```sh
./gradlew :milau-benchmarks:benchmark
```

## Contributing

Contributions are very welcome, the more the merrier. Report bugs and suggest features in the [issues](https://github.com/kigsmtua/milau/issues). For a code change, open a pull request against `master` with tests, and check that `./gradlew build` passes. Everyone taking part follows the [code of conduct](CODE_OF_CONDUCT.md).

## Versioning

Milau follows [Semantic Versioning](https://semver.org/). Development happens on `master`, currently `1.0.0-SNAPSHOT`, and releases are tagged. The [changelog](CHANGELOG.md) lists what each release brings, and [RELEASING.md](RELEASING.md) explains how one is made.

## License

Milau is licensed under the [Apache License, Version 2.0](LICENSE). Copyright 2018-2026 John Kiragu.
