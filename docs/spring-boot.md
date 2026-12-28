# Spring Boot

`milau-spring-boot-starter` configures Milau in a Spring Boot application: the job clients, the storage, a background job server tied to the application's lifecycle, a `JobActivator` that calls lambda jobs on beans, `@Recurring` scanning, a health indicator and Micrometer metrics. It supports **Spring Boot 4** and **Spring Boot 3.5**, on Java 25 or later; the same jar adapts to the line it runs on, and CI runs its tests on both (`test` on 4.2, `boot3Test` on 3.5).

## Setup

Add the starter and the storage module you want. The starter brings `milau-core` and `milau-micrometer`; it does not bring Spring Boot, a storage module, actuator or Micrometer, so it works with whatever the application already has.

```kotlin
dependencies {
    implementation("io.github.kigsmtua:milau-spring-boot-starter:1.0.0-SNAPSHOT")
    implementation("io.github.kigsmtua:milau-storage-postgres:1.0.0-SNAPSHOT") // or milau-storage-redis
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
}
```

Then inject the clients:

```java
@RestController
class SignupController {
    private final JobClient jobs;
    private final WelcomeMailer mailer;

    @PostMapping("/signups")
    SignedUp signUp(@RequestBody Signup signup) {
        long userId = users.create(signup.email());
        jobs.enqueue(() -> mailer.sendWelcome(userId)); // runs later, on the WelcomeMailer bean
        ...
    }
}
```

The [sample application](../milau-spring-boot-sample) does exactly this on PostgreSQL, with a recurring job, health and metrics. `./gradlew :milau-spring-boot-sample:bootTestRun` runs it against a PostgreSQL in a container; its integration test runs in the build.

## What the starter configures

Every bean backs off when the application defines its own of the same type.

| Bean | What |
|---|---|
| `JobStorage` | Chosen by `milau.storage.type`; see [storage](#storage). |
| `JsonMapper` | Milau's `JacksonJsonMapper`. |
| `JobClient` | Creates jobs. `JobClientFilter` beans change the options of the jobs it creates; see [tracing](#tracing). |
| `RecurringJobClient` | Creates, triggers and deletes recurring jobs, when the storage is a `RecurringJobStorage` (all of Milau's are). |
| `JobActivator` | A `SpringJobActivator`: lambda jobs are called on the bean of the type they name; see [lambda jobs](lambda-jobs.md#jobactivator). |
| `JobHandlerRegistry` | Every `JobHandler` bean, under the job type of its request class. A handler declared as a lambda needs its request type in its declaration: `@Bean JobHandler<SendWelcomeEmail> welcome()`. |
| `BackgroundJobServer` | Unless `milau.background-job-server.enabled=false`; see [the server](#the-background-job-server). |
| health indicator `milau` | When actuator's health support is there; see [health](#health). |
| `MilauMetrics` | From `milau-micrometer`, when Micrometer is there; see [metrics](#metrics). |

## Storage

`milau.storage.type` picks the storage, unless the application defines a `JobStorage` bean:

| Value | Storage |
|---|---|
| `auto` (default) | PostgreSQL if `milau-storage-postgres` is on the classpath and there is a `DataSource` bean; else Redis if `milau-storage-redis` is on the classpath and there is a Jedis `UnifiedJedis` bean or a Spring Data Redis `RedisConnectionFactory`; else in memory, with a warning in the log. |
| `postgres` | PostgreSQL, through the application's `DataSource`. Startup fails if there is none, or if `milau-storage-postgres` is missing. |
| `redis` | Redis, the same way. |
| `memory` | In memory: jobs are lost when the application stops, and other instances do not see them. For tests and trying Milau out. |

**PostgreSQL** uses the application's `DataSource` (Spring Boot's HikariCP pool, normally) and applies Milau's schema migrations on startup into `milau.storage.postgres.schema`. Each operation runs in a transaction of its own on a connection it borrows: a job enqueued inside a Spring `@Transactional` method is stored at once, whether or not the transaction commits. To store jobs in your own transaction, use `PostgresJobStorage.transactional(connection)`; see [PostgreSQL](storage-postgres.md).

**Redis** uses the application's `UnifiedJedis` bean, such as a `RedisClient`, when there is one. Otherwise it reads the standalone settings of the Spring Data Redis connection factory, Lettuce (Spring Boot's default) or Jedis: host, port, database, user name, password, SSL, client name and timeout. It then opens a Jedis pool of its own to the same server, of `milau.storage.redis.max-connections`. That pool is not a `UnifiedJedis` bean, so the application's own beans are unaffected. SSL uses the JVM's default trust store. A Sentinel, Cluster or Unix-socket factory is not translated, and startup says so: define a `UnifiedJedis` bean, such as a `RedisSentinelClient` or `RedisClusterClient`, for those. See [Redis](storage-redis.md) for how to configure Redis so jobs survive a restart.

## Jobs, handlers and recurring jobs

- **Handlers:** every `JobHandler` bean runs its request type's jobs.
- **Lambda jobs:** `jobs.enqueue(() -> mailer.sendWelcome(userId))` or `jobs.<WelcomeMailer>enqueue(m -> m.sendWelcome(userId))`. The server calls the method on the `WelcomeMailer` bean, the primary one if there are several. If no bean has the type, it makes a new instance with the no-argument constructor. The bean is looked up on every run, so scoped and prototype beans work as Spring defines them, and a bean's proxies (`@Transactional`, for example) apply.
- **Recurring jobs:** `@Recurring` on a `JobHandler` bean's class, as in [scheduling](scheduling.md#recurring), or on a bean method with no parameters:

  ```java
  @Component
  class SignupReport {
      @Recurring(id = "signups.daily-report", cron = "55 23 * * *")
      public void reportToday() { ... }
  }
  ```

  Once every singleton exists, the starter scans each bean's runtime class, including proxied ones, so a `@Bean` method that declares an interface is scanned by the class it returns. A lazy or non-singleton bean not created yet is scanned by its declared type. The server registers the recurring jobs when it starts. Registering is idempotent, so every instance does it. An invalid annotation fails startup, and so does `@Recurring` on a class that is not a `JobHandler`. Removing an annotation does not delete its recurring job: delete it with `RecurringJobClient.delete`. A bean proxied through its class, Spring Boot's default (`spring.aop.proxy-target-class=true`), works like any other. A bean proxied through its interfaces (a JDK proxy) is scanned by its target's class, but a run cannot reach the target through the proxy: its static `@Recurring` methods work, and an instance `@Recurring` method fails startup. Proxy the bean's class, or put the method on a bean that is not proxied through its interfaces. Each run of an instance `@Recurring` method resolves the bean by its class, as `getBean` does, so when several beans have that class and Spring cannot pick one, startup fails: mark one `@Primary` or the others `@Fallback`, or declare the recurring job with `RecurringJobClient` or a `JobHandler` instead.

## The background job server

The server starts once the application context is refreshed, so no job runs against a half-built context. It stops when the context closes, before any bean is destroyed. Stopping is the server's graceful shutdown: it stops claiming, lets running jobs finish for up to `milau.background-job-server.shutdown-timeout`, then interrupts the rest and hands them back to storage for another server. It stops on a virtual thread, in the same lifecycle phase as the web server's graceful shutdown, so in-flight requests and running jobs drain together. Keep `spring.lifecycle.timeout-per-shutdown-phase` (30 seconds by default) longer than `shutdown-timeout`. If the phase times out first, closing the server still waits for its shutdown before storage closes. A stopped server cannot be started again, so stopping and restarting the context (`ConfigurableApplicationContext.stop()` then `start()`, or a CRaC checkpoint and restore) is not supported.

Set `milau.background-job-server.enabled=false` in an application that only creates jobs, for other applications' servers to run. Its `JobClient` and `RecurringJobClient` work as usual.

`JobFilter` beans are added to the server, in `@Order`. A `RetryFilter` bean replaces the default retry policy:

```java
@Bean
RetryFilter retries() {
    return RetryFilter.exponential(Duration.ofSeconds(30), Duration.ofHours(2));
}
```

## Properties

| Property | Default | Meaning |
|---|---|---|
| `milau.storage.type` | `auto` | `auto`, `postgres`, `redis` or `memory`. |
| `milau.storage.postgres.schema` | `public` | The schema of Milau's tables. |
| `milau.storage.postgres.apply-migrations` | `true` | Apply migrations on startup; when false, only check they are applied. |
| `milau.storage.redis.key-prefix` | `milau` | The prefix of every key. |
| `milau.storage.redis.max-connections` | `32` | The size of the Jedis pool Milau opens from a Spring Data Redis factory. |
| `milau.storage.redis.max-wait` | `10s` | How long an operation waits for a connection of that pool. |
| `milau.background-job-server.enabled` | `true` | Run a background job server. |
| `milau.background-job-server.name` | host and pid | The server's name. |
| `milau.background-job-server.queues` | `default` | The queues to claim from. |
| `milau.background-job-server.worker-count` | 8 per processor | Jobs run at once, each on a virtual thread. |
| `milau.background-job-server.poll-interval` | `1s` | Wait after a queue ran dry. |
| `milau.background-job-server.lease-duration` | `30s` | How long a claim keeps a job from other servers. |
| `milau.background-job-server.heartbeat-interval` | `5s` | Heartbeat and master election. |
| `milau.background-job-server.server-timeout` | 4 heartbeats | Silence before the master forgets a server. |
| `milau.background-job-server.shutdown-timeout` | `30s` | How long shutdown waits for running jobs. |
| `milau.background-job-server.succeeded-retention` | `36h` | How long SUCCEEDED jobs are kept. |
| `milau.background-job-server.deleted-retention` | `36h` | How long DELETED jobs are kept. |
| `milau.background-job-server.missed-run-threshold` | `1m` or a takeover | When a late recurring slot counts as missed. |
| `milau.metrics.enabled` | `true` | Publish the Micrometer metrics. |
| `milau.metrics.refresh-interval` | `15s` | How old the counts read from storage may get. |
| `management.health.milau.enabled` | `true` | Contribute the `milau` health indicator. |

The [background job server](background-job-server.md) explains the server settings. The jar carries configuration metadata, so IDEs complete and document these properties.

## Health

With Spring Boot's actuator, the health endpoint has a `milau` component. It is `UP` while storage answers (it reads the registered servers) and `DOWN` with the error when storage does not. Its details name the storage and count the servers; when the application runs a server, they also give its id, whether it is the master, and how many jobs it is running. On Spring Boot 4 the indicator implements `spring-boot-health`'s `HealthIndicator`; on Spring Boot 3, actuator's.

## Metrics

With Micrometer on the classpath, the starter sets up every meter of [`milau-micrometer`](metrics.md#meters), and Spring Boot binds them to its meter registries: job counts by state, enqueue, success, retry and failure counters, processing time, queue latency, worker utilization and storage call times. The `milau.server.*` gauges exist only when the application runs a server. `milau.metrics.refresh-interval` is how old the counts read from storage may get.

The counters and storage timers cover the starter's `JobClient`, `RecurringJobClient` and `BackgroundJobServer`. The `JobStorage` bean itself is not wrapped, so you can still inject it as a `PostgresJobStorage`, and calls you make on it are not measured. To measure a client, server or dashboard of your own, give it `milauMetrics.instrument(storage)`.

To wrap the storage those three use in your own way, define a `JobStorageDecorator` bean.

## Tracing

Add `milau-opentelemetry` and define a `MilauTracing` bean. It is both a `JobClientFilter` and a `JobFilter`, so the starter adds it to the client and the server; see [tracing](tracing.md).

## JMX

Define a `MilauJmx` bean; see [JMX](jmx.md).
