# Tracing

`milau-opentelemetry` connects jobs to your [OpenTelemetry](https://opentelemetry.io/) traces. The trace that creates a job goes with it to the server that runs it, in this process or another, and every attempt gets a span. `milau-core` does not depend on it.

```kotlin
implementation("io.github.kigsmtua:milau-opentelemetry:1.0.0-SNAPSHOT")
```

```java
MilauTracing tracing = MilauTracing.create(openTelemetry);

JobClient jobs = new JobClient(storage).withFilter(tracing);           // captures the trace
BackgroundJobServer server = BackgroundJobServer.builder(storage, handlers)
        .filter(tracing)                                               // restores it, records spans
        .build();
```

`openTelemetry` is your `OpenTelemetry` instance, or `GlobalOpenTelemetry.get()` with the Java agent. With Spring Boot, one bean covers the starter's client and server:

```java
@Bean
MilauTracing milauTracing(OpenTelemetry openTelemetry) {
    return MilauTracing.create(openTelemetry);
}
```

## In the job descriptor

The client writes the current trace context to the job's metadata in the [W3C format](https://www.w3.org/TR/trace-context/), under `traceparent` and, if there is one, `tracestate`. It always uses that format, whatever propagators the application uses for HTTP, so [a server in any language](job-descriptor.md#trace-context) can continue the trace.

- Without a current span, no trace is written, and the job's run starts a trace of its own.
- Trace metadata that you set yourself in `JobOptions` is kept.
- A job is never refused because of tracing: what does not fit the metadata limits is left out.

`MilauTracing.create(openTelemetry).withBaggage()` also carries the OpenTelemetry baggage, under `baggage`. It is off by default because baggage may hold personal data, and a job's metadata is stored and shown on the dashboard.

Recurring jobs do not carry a trace: each of their runs starts its own, triggered runs included.

## The spans

Each attempt has one span, of kind `CONSUMER`, whose parent is the span that created the job. It is current while the handler runs, so spans of the handler's HTTP and database calls are its children. It covers the filters after this one and the handler, not the storing of the outcome.

The name is `process` and the job type, such as `process email.send-welcome`. A [lambda job](lambda-jobs.md)'s span is named after its method, such as `process Mailer.sendWelcome`.

| Attribute | Value |
|---|---|
| `messaging.system` | `milau` |
| `messaging.operation.type`, `messaging.operation.name` | `process` |
| `messaging.destination.name` | The queue |
| `messaging.message.id` | The job's id |
| `milau.job.type`, `milau.job.name` | The job's type and name |
| `milau.job.attempt` | The attempt, counting from 1 |
| `error.type` | On a failed attempt, the exception's class |

A failed attempt has the status `ERROR` and records the exception, also when the job is retried.

`Context.current()` belongs to the thread that runs the job. Wrap work that the handler gives to other threads, for example with `Context.taskWrapping(executor)`.
