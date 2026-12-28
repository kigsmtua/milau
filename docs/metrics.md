# Metrics

`milau-micrometer` publishes Milau's metrics to any [Micrometer](https://micrometer.io/) registry, such as Prometheus, Datadog or OTLP. It needs no framework, and `milau-core` does not depend on it. With Spring Boot the [starter](spring-boot.md#metrics) sets it up for you.

```kotlin
implementation("io.github.kigsmtua:milau-micrometer:1.0.0-SNAPSHOT")
```

```java
MilauMetrics metrics = new MilauMetrics(storage);
metrics.bindTo(registry);                              // before jobs run

JobStorage measured = metrics.instrument(storage);     // counts jobs, times storage calls
JobClient jobs = new JobClient(measured);
BackgroundJobServer server = BackgroundJobServer.builder(measured, handlers)
        .filter(metrics)                               // times jobs; add it before your other filters
        .build();
metrics.monitor(server);                               // the server's gauges
server.start();
```

Each step adds its own meters, so leave out what you do not need.

## Meters

**From `bindTo`**, for the whole cluster:

| Meter | Type | Tags | What |
|---|---|---|---|
| `milau.jobs` | gauge | `state` | Jobs in storage in each state (`scheduled`, `enqueued`, `processing`, `succeeded`, `failed`, `deleted`). |
| `milau.servers` | gauge | | Background job servers registered in storage. |

**From `instrument(storage)`**, for what goes through the measured storage:

| Meter | Type | Tags | What |
|---|---|---|---|
| `milau.jobs.enqueued` | counter | `queue`, `type`, `state` | Jobs created, runs of recurring jobs included. `state` is `enqueued`, or `scheduled` for a job created for later. |
| `milau.jobs.succeeded` | counter | `queue`, `type` | Jobs completed. |
| `milau.jobs.retried` | counter | `queue`, `type` | Failed attempts scheduled for a retry. |
| `milau.jobs.failed` | counter | `queue`, `type` | Jobs moved to FAILED: no retry was left. |
| `milau.storage.operations` | timer | `operation`, `outcome` | Storage calls. `operation` is the method of the [storage SPI](storage-spi.md#operations), such as `claim`. `outcome` is `success`; `refused` when storage answered and declined, such as on a version conflict, which is normal when servers race; or `error`, such as when storage is unreachable. |

**From `filter(metrics)`**, for the jobs the server runs:

| Meter | Type | Tags | What |
|---|---|---|---|
| `milau.jobs.processing` | timer | `queue`, `type`, `outcome` | How long each attempt ran: the filters after this one and the handler. `outcome` is `success` or `failure`. |
| `milau.jobs.queue.latency` | timer | `queue`, `type` | How long each job was ready to run before a server claimed it. A scheduled job or a retry counts from when it was due. A job taken over from a crashed server is left out. |

**From `monitor(server)`**, for this application's servers together, without those that are closed:

| Meter | Type | What |
|---|---|---|
| `milau.server.jobs.running` | gauge | Jobs running now. |
| `milau.server.workers` | gauge | Jobs that can run at once. |
| `milau.server.workers.utilization` | gauge | Running jobs as a share of the workers, from 0 to 1. |
| `milau.server.master` | gauge | 1 while one of the servers is the master, else 0. |
| `milau.server.paused` | gauge | 1 while one of the servers is [paused](background-job-server.md#pausing), else 0. |

Every [lambda job](lambda-jobs.md) has the type `jvm:method`, so give lambda jobs you want to tell apart queues of their own.

## Good to know

- **Rates** come from the counters. In Prometheus, `sum by (type) (rate(milau_jobs_failed_total[5m]))` is the failures per second of each job type.
- **What to alert on:** `milau.jobs.failed` rising, `milau.jobs.queue.latency` growing while `milau.server.workers.utilization` is near 1 (too few workers), and `milau.storage.operations` with outcome `error`.
- **The storage gauges never make a scrape wait for storage.** A scrape that finds the counts older than 15 seconds starts a refresh on a virtual thread and reports the previous counts meanwhile, or NaN before the first. A refresh costs one count per state and one read of the servers. `new MilauMetrics(storage, refreshInterval)` changes the interval.
- **Counters and timers appear with their first event**, in the registries bound at that time.
- **Jobs in your own transaction:** measure the transactional view, `metrics.instrument(storage.transactional(connection))`. Its jobs are counted when they are written, so they stay counted if the transaction rolls back.
