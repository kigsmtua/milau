# Job descriptor, schema version 1

A job descriptor says what a Milau job runs. It is plain JSON, so code in any language can create jobs, read them and run them. The Java SDK reads and writes it with `JobDescriptorJson` and holds it as `JobDescriptor`.

A descriptor never changes after the job is created. The job's state, attempts, lease and history are kept by the storage provider beside the descriptor (see [job states](job-states.md)).

- Machine-readable schema: [`schemas/job-descriptor-v1.schema.json`](schemas/job-descriptor-v1.schema.json) (JSON Schema 2020-12).
- Example: [`schemas/job-descriptor-v1.example.json`](schemas/job-descriptor-v1.example.json). The Java tests read this file, so the example always matches the code.

## Example

```json
{
  "schemaVersion": 1,
  "id": "01a29819-624b-7c3a-8f2e-4d1c9a7b6e50",
  "type": "email.send-welcome",
  "queue": "emails",
  "name": "Send welcome email to user 42",
  "args": {
    "userId": 42,
    "locale": "en-GB",
    "discount": 0.15
  },
  "labels": ["onboarding", "tenant:acme"],
  "metadata": {
    "traceparent": "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
  },
  "maxRetries": 5,
  "createdAt": "2026-12-21T10:15:30.123456Z"
}
```

## Fields

Lengths count Unicode code points.

| Field | Required | Type | Rules | Default |
|---|---|---|---|---|
| `schemaVersion` | yes | integer | Always `1` for this schema. | – |
| `id` | yes | string | An [RFC 9562](https://www.rfc-editor.org/rfc/rfc9562) version 7 UUID in canonical form. Writers emit lower case. Its timestamp is the creation time to the millisecond, so ids sort by creation. | – |
| `type` | yes | string | The logical job type: 1–128 characters of `A-Z a-z 0-9 . _ : -`, starting with a letter or digit. A handler registry maps it to code. It is never a class name, so code can be renamed and other languages can run the job. | – |
| `queue` | no | string | Same character rules as `type`, at most 64 characters. Workers claim jobs per queue. | `"default"` |
| `name` | no | string | Text for people, shown by dashboards: 1–256 characters, not blank, no control characters. | the `type` |
| `args` | yes | object | The handler's arguments as named members. Any JSON values. Numbers must keep their exact value: readers must not round `0.15` or a 20-digit integer. | – |
| `labels` | no | array of strings | At most 16 labels, each 1–64 characters, not blank, no control characters. Writers emit no duplicates; readers drop any. Order is kept. | `[]` |
| `metadata` | no | object of strings | At most 64 entries. Keys are 1–128 characters, not blank, no control characters; values are strings of at most 4096 characters. For integrations such as [trace context](#trace-context). Writers emit keys sorted. | `{}` |
| `maxRetries` | no | integer | How many times a failed attempt may be retried: 0–100. | `10` |
| `createdAt` | yes | string | When the job was created, as an [RFC 3339](https://www.rfc-editor.org/rfc/rfc3339) timestamp. Writers emit UTC with a `Z` suffix, to the microsecond at most; readers accept any offset. | – |

Writers emit every field, in the order above.

## Trace context

These metadata keys are reserved for the trace that created the job. All are optional.

| Key | Value |
|---|---|
| `traceparent` | The creating span, as in the [W3C `traceparent` header](https://www.w3.org/TR/trace-context/#traceparent-header) |
| `tracestate` | Vendor data for that trace, as in the W3C `tracestate` header |
| `baggage` | The creator's baggage, as in the [W3C `baggage` header](https://www.w3.org/TR/baggage/) |

A client in any language writes them from its current trace context. A server that runs the job makes the span in `traceparent` the parent of the attempt's span. A missing or malformed `traceparent` starts a new trace and is never an error. In Java, [`milau-opentelemetry`](tracing.md) does both.

## Compatibility rules

- **Readers refuse a `schemaVersion` they do not know.** A change that would make an older reader misread a job gets a new schema version.
- **Readers ignore fields they do not know.** Adding an optional field with a default is a compatible change and keeps version 1.
- **Readers fill the defaults** of missing optional fields, so a minimal document is valid:

  ```json
  {"schemaVersion": 1, "id": "01a29819-624b-7c3a-8f2e-4d1c9a7b6e50", "type": "email.send-welcome", "args": {}, "createdAt": "2026-12-21T10:15:30Z"}
  ```

- **Timestamps are kept to the microsecond.** Finer precision is truncated, so a job reads back the same from every storage provider.

## Arguments in Java

A Java job request is a record annotated with `@JobType`. The record's components become `args`, written by the configured `JsonMapper` (Jackson by default):

```java
@JobType("email.send-welcome")
record SendWelcomeEmail(long userId, String locale, BigDecimal discount) implements JobRequest {}
```

A handler in another language registers for `email.send-welcome` and reads the same `args` object.

## Lambda jobs: the reserved type `jvm:method`

A job written as a Java or Kotlin lambda, such as `client.enqueue(() -> mailer.sendWelcome(42, "en-GB"))`, has the type `jvm:method`. Its `args` name a JVM method and hold its arguments:

```json
"args": {
  "handler": "com.acme.Mailer#sendWelcome(long,java.lang.String)",
  "argumentTypes": ["long", "java.lang.String"],
  "arguments": [42, "en-GB"]
}
```

Only a JVM runs these jobs, but any reader can read them. No handler may register `jvm:method`. See [lambda jobs](lambda-jobs.md).
