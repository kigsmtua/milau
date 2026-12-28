# Changelog

This file lists the notable changes in each release of Milau. Versions follow [Semantic Versioning](https://semver.org/).

## 1.0.0 - Unreleased

Milau 1.0 is a complete rewrite. It shares no code, API or stored data with 0.1.0, so there is no upgrade path: finish the jobs of 0.1.0 before you switch. It needs Java 25 or later.

### Added

- **Jobs as typed requests.** A `JobRequest` with a `JobHandler`, created through `JobClient` to run now or at a given time, one at a time or in bulk. Each job has a queue, a name, labels, metadata and a retry limit.
- **Lambda jobs.** `jobs.enqueue(() -> mailer.sendWelcome(userId))` stores the method call, and the server calls it on an object from a `JobActivator`, such as an IoC container.
- **Recurring jobs.** Cron expressions and fixed intervals in any time zone, a policy for missed runs, and the `@Recurring` annotation.
- **Background job server.** Runs each job on a virtual thread, claims jobs under leases, retries failures with exponential back-off, takes over the jobs of crashed servers and shuts down gracefully. Delivery is at least once.
- **Storage.** PostgreSQL 16 or later, including job creation inside your own transaction; Redis 7 or later; and an in-memory provider for tests and development.
- **Dashboard.** An embeddable web UI with a REST API and live updates. It shows jobs, recurring jobs and servers, and can requeue or delete jobs.
- **Job logs and progress**, written by a running job and shown live on the dashboard.
- **Pausing a server.** `BackgroundJobServer.pause()` stops a server from claiming jobs until `resume()`, while its running jobs go on.
- **Metrics.** `milau-micrometer` publishes job, server and storage metrics to any Micrometer registry, with or without Spring.
- **Tracing.** `milau-opentelemetry` carries the OpenTelemetry trace that creates a job to the server that runs it, and records a span for each attempt.
- **JMX.** `MilauJmx` shows servers and storage as MBeans, with operations to pause and resume a server.
- **Spring Boot starter** for Spring Boot 4 and 3.5, with a health indicator and, through `milau-micrometer`, Micrometer metrics.
- **Storage SPI** with a conformance suite in `milau-test-fixtures`, for writing your own storage provider.
- **Job descriptor**, a documented, language-neutral JSON form of a job.
- **Benchmarks** of enqueue throughput, processing throughput and latency on each storage, with the load harness that measures them.

### Changed

- The license is now Apache-2.0. Version 0.1.0 was released under the MIT License.
- The single `Milau` artifact is replaced by separate modules, starting with `milau-core`. The groupId is still `io.github.kigsmtua`.

### Removed

- The 0.1.0 API (`Client`, `Worker`, `Config` and `@Task`) and its command line.

## 0.1.0 - 2018-12-12

The first release: a task queue on Redis with delayed jobs and priorities, for Java 8.
