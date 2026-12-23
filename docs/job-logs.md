# Job logs and progress

A running job can write a log and report how far it has got. Both are stored with the job, and the [dashboard](dashboard.md) shows them on the job's page while the job runs.

```java
public void handle(ImportCustomers request, JobContext context) {
    List<Row> rows = read(request.file());
    context.logger().info("Importing {} rows from {}", rows.size(), request.file());
    for (int i = 0; i < rows.size(); i++) {
        save(rows.get(i));
        context.progress(i + 1, rows.size());
    }
}
```

![A running job: its progress bar and its log](images/dashboard-job-running.webp)

## Getting the context

| Where | How |
|---|---|
| A `JobHandler` | The `context` argument of `handle` |
| Code the handler calls | `JobContext.current()`, which is empty when no job runs on the thread |
| A [lambda job](lambda-jobs.md)'s method | A parameter of type `JobContext`, or `JobContext.current()` |

For a lambda job, pass `null` for the context when you create the job. The server supplies it when the job runs:

```java
client.<Importer>enqueue(importer -> importer.run("customers.csv", null));

public void run(String file, JobContext context) { ... }
```

`JobContext.current()` is a `ScopedValue` bound to the thread that runs the job. A thread that the job starts itself, such as one of an executor, does not see it. Give that thread the context, whose methods may be called from any thread, or run its code with `context.call(...)`.

## Logging

`context.logger()` is an SLF4J `Logger`, so parameters, exceptions and the fluent API work as usual. `DEBUG`, `INFO`, `WARN` and `ERROR` are on; `TRACE` is off. It writes to the job's log only, not to the application's log.

To send a class's existing logging to both, wrap its logger:

```java
private static final Logger log = JobLoggers.tee(LoggerFactory.getLogger(Mailer.class));
```

Everything goes to the application's log as before. A line written on a thread that runs a job goes to that job's log too. The levels the application's logger has turned on apply to both, except that `TRACE` never goes to the job's log.

Milau does not capture loggers that are not wrapped, such as those of libraries the job calls.

## Progress

| Call | Shown as |
|---|---|
| `context.progress(done, total)` | The percentage, rounded down, with "`done` of `total`" |
| `context.progress(percent)` | The percentage, 0 to 100 |

Each report replaces the one before. Progress belongs to one run of the job: when a job is retried, its bar is gone until the new attempt reports. The same goes for a job that a stopping server hands back and another server starts again. Progress says nothing about the outcome, so a job may succeed without ever reaching 100%.

## Limits

| Limit | Value | Beyond it |
|---|---|---|
| Lines kept per job, over all its attempts | 1000 | The oldest are dropped. Lines are numbered from 1, so the first number kept tells how many are gone. |
| Characters per message, a logged exception's stack trace included | 2000 | The message is cut, and ends in `… [truncated]`. |

The limits are constants in `JobConstraints`, the same for every storage provider.

## When it is stored

Writing a line or reporting progress only adds to memory, so it never waits for storage and never fails the job. The server stores what a job wrote every half second, on a virtual thread, and stores the rest before it stores the job's outcome. So whoever sees a finished job sees its whole log, unless storage was failing just then.

- **Storage unreachable.** The server keeps trying while the job runs, and once more after the outcome. In the meantime it holds up to 999 lines. If older ones had to go, a `WARN` line starting with `[milau]` says how many.
- **Crash.** A server that is killed loses what its jobs wrote in about the last half second.
- **Cost.** A job costs at most about four storage calls a second, two for its log and two for its progress, however much it writes. A job that writes nothing costs none.

Logs and progress are kept beside the job. They are not part of the [job descriptor](job-descriptor.md), and writing them does not change the job's version. They go when the job is purged.

## Reading them

- The dashboard's REST API has `GET jobs/{id}/log`, and `progress` in a job's detail. Its event stream can [follow a job](dashboard.md#live-updates).
- In Java, use `JobStorage.findLog(id, afterSequence, limit)` and `JobStorage.findProgress(id)`.

## Testing a handler

`JobContext.of(job)` discards what the job writes. Give it a `JobOutput` of your own with `withOutput(...)` to check it. The interface has two methods, `log(level, message)` and `progress(done, total)`.
