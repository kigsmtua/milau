# Scheduling

Milau runs a job now (`JobClient.enqueue`), at a time (`JobClient.schedule`), or on a schedule, as a **recurring job**. This page covers recurring jobs, the cron dialect, time zones and daylight saving time, missed runs, and bulk enqueue.

```java
RecurringJobClient recurring = new RecurringJobClient(storage); // InMemoryJobStorage, PostgresJobStorage or RedisJobStorage

recurring.createOrUpdate("reports.daily",
        Schedule.cron("0 9 * * MON-FRI", ZoneId.of("Africa/Nairobi")),
        new DailyReport("sales"));

recurring.createOrUpdate("inventory.sync",
        Schedule.every(Duration.ofMinutes(15)),
        new SyncInventory(),
        JobOptions.defaults().withQueue("sync"),
        MissedRunPolicy.SKIP);

recurring.trigger("reports.daily");   // one extra run now; the schedule is unchanged
recurring.delete("inventory.sync");   // no more runs; runs already made still run
```

A running [background job server](background-job-server.md) makes the runs. Nothing else is needed.

## Recurring jobs

A recurring job has a stable **id** and a **definition**: a schedule, and the template each run's job is made from (type, args, queue, name, labels, metadata, retry limit). Every run is an ordinary job: it is retried, recorded and purged like any other.

| Operation | What it does |
|---|---|
| `createOrUpdate(id, schedule, request[, options[, missedRunPolicy]])` | Creates the recurring job, or updates the one with this id. Saving the same definition again changes nothing, so it is safe on every application start. If the schedule changed, the next run moves to the new schedule's first slot from now; any other change keeps the next run. |
| `createOrUpdate(id, schedule, [serviceClass,] job[, options[, missedRunPolicy]])` | The same for a [lambda job](lambda-jobs.md), such as `() -> reports.rebuild("sales")`, or `Reports.class, r -> r.rebuild("sales")`. The lambda's arguments are worked out once, when the recurring job is created or updated, and every run gets them. |
| `trigger(id)` | Creates one ENQUEUED run now, outside the schedule. |
| `delete(id)` | Deletes the recurring job. Runs already made are kept and still run. |
| `find(id)`, `list(page)` | Read recurring jobs; `list` pages by id. |

Ids are up to 128 characters of `[A-Za-z0-9._:-]`, starting with a letter or digit, like job types.

Each run carries two metadata entries a handler can read from its `JobContext`:

- `milau.recurring-job-id`: the recurring job's id;
- `milau.recurring-slot`: the slot the run is for, as an ISO-8601 instant. A triggered run has none.

A definition holds at most 62 metadata entries of its own, leaving room for these two.

### `@Recurring`

Annotate a handler class to make it recurring. Every server registers the recurring jobs its handlers declare when it starts:

```java
@JobType("reports.nightly")
record NightlyReport() implements JobRequest {}

@Recurring(id = "reports.nightly", cron = "0 2 * * *", zone = "Africa/Nairobi")
final class NightlyReportHandler implements JobHandler<NightlyReport> {
    public void handle(NightlyReport request, JobContext context) { ... }
}
```

| Attribute | Default | Meaning |
|---|---|---|
| `id` | required | The recurring job's id. |
| `cron` | | A cron expression. Give exactly one of `cron` and `interval`. |
| `interval` | | An ISO-8601 duration, such as `PT15M`. |
| `zone` | `UTC` | The time zone the cron expression is read in. |
| `queue` | `default` | The queue the runs go to. |
| `missedRunPolicy` | `RUN_ONCE` | What to do about missed runs. |

Each run's args are `{}`, so the request should be a record without components. To give runs args, use `RecurringJobClient`. An invalid annotation, or two handlers with the same id, fails `JobHandlerRegistry.Builder.build()`.

`@Recurring` can also go on a method with no parameters. Each run is then a [lambda job](lambda-jobs.md) that calls the method, on an object the server's `JobActivator` supplies (none for a static method):

```java
@Service
class Reports {
    @Recurring(id = "reports.rebuild", interval = "PT15M")
    public void rebuildAll() { ... }
}
```

An IoC integration finds these methods: the [Spring Boot starter](spring-boot.md) scans its beans. Without one, read them with `RecurringDeclarations.ofMethod` and give them to the server with `BackgroundJobServer.Builder.recurringJobs`.

A server whose storage cannot keep recurring jobs refuses to build. If storage is unreachable when the server starts, the server keeps trying to register its recurring jobs. Removing the annotation does not delete the recurring job: delete it with `RecurringJobClient.delete`.

## Schedules

A schedule is a sequence of **slots**: the instants it fires at. A slot is always a whole second. Every server, and every SDK, computes the same slots from the same schedule.

- `Schedule.cron(expression)` or `Schedule.cron(expression, zone)`: a cron expression read in a time zone (UTC by default).
- `Schedule.every(duration)`: an interval of at least one second, in whole seconds. Its slots are whole multiples of the interval since `1970-01-01T00:00:00Z`, so an hourly interval fires on the hour (UTC). Time zones and daylight saving time do not affect it.

A schedule's text form, `expression()`, is the cron expression or the ISO-8601 duration (`PT15M`). `Schedule.parse(expression, zone)` reads it back: text starting with `P` is an interval, which has no zone.

## Cron dialect

Milau has its own cron parser. Five fields, or six with seconds first:

```
┌───────────── second (0-59), only in the six-field form
│ ┌─────────── minute (0-59)
│ │ ┌───────── hour (0-23)
│ │ │ ┌─────── day of month (1-31)
│ │ │ │ ┌───── month (1-12 or JAN-DEC)
│ │ │ │ │ ┌─── day of week (0-7 or SUN-SAT; 0 and 7 are Sunday)
│ │ │ │ │ │
* * * * * *
```

| Syntax | Meaning | Example |
|---|---|---|
| `*` | every value | `* * * * *` every minute |
| `n` | one value | `30 9 * * *` at 09:30 |
| `a-b` | a range | `0 9-17 * * *` on the hour, 09:00 to 17:00 |
| `*/n`, `a-b/n`, `a/n` | every `n`th value, of all, of a range, or from `a` | `*/15 * * * *`, `0 8-18/2 * * *`, `5/20 * * * *` |
| `a,b,c` | a list of any of the above | `0 9,13,17 * * *` |
| names | months and days of the week, in any case | `0 9 * JAN,JUL MON-FRI` |
| `?` | `*`, in the two day fields only | `0 0 ? * SUN` |
| `L` | day of month: the last day | `0 0 L * *` |
| `L-n` | day of month: `n` days before the last | `0 0 L-2 * *` |
| `LW` | day of month: the last weekday (Monday to Friday) | `0 18 LW * *` |
| `nW` | day of month: the weekday nearest day `n`, within the month | `0 9 15W * *` |
| `nL` | day of week: the last such day of the month | `0 0 * * 5L` the last Friday |
| `n#k` | day of week: the `k`th such day of the month (1-5) | `0 0 * * MON#2` the second Monday |

Macros: `@yearly` and `@annually` (`0 0 1 1 *`), `@monthly` (`0 0 1 * *`), `@weekly` (`0 0 * * 0`), `@daily` and `@midnight` (`0 0 * * *`), and `@hourly` (`0 * * * *`).

**Day of month and day of week.** As in classic cron, when both day fields are restricted (neither starts with `*` or `?`), a day matches if *either* matches: `0 0 1 * MON` fires on the first of each month and on every Monday. When either starts with `*` or `?`, a day must match both: `0 0 */2 * MON` fires on Mondays that fall on odd days of the month.

Refused, with an `IllegalArgumentException` that names the field: anything outside these forms, values out of range, backwards ranges (`5-1`), zero steps, `?` outside the day fields, a day-of-week `L` without a day, `#` above 5, other macros such as `@reboot`, and expressions that never fire, such as `0 0 30 2 *`. Expressions are normalized: whitespace collapses to one space and names are upper-cased, so `0 9 * * mon-fri` equals `0 9 * * MON-FRI`.

## Time zones and daylight saving time

A cron expression names wall-clock times in its zone. When the clocks change:

- **Spring forward:** a wall-clock time that does not exist that day is **skipped**. In `America/New_York`, `30 2 * * *` does not run on the day the clocks jump from 02:00 to 03:00, and runs at 02:30 every other day.
- **Fall back:** a wall-clock time that happens twice runs **once**, at its first occurrence. `30 1 * * *` runs at 01:30 EDT and not again at 01:30 EST.
- **Hourly and more often:** a schedule whose hour field matches every hour (`0 * * * *`, `*/15 * * * *`) follows real time instead: it runs in both passes of the repeated hour, so it never pauses for an hour. In a zone whose clocks move by 30 minutes, such as `Australia/Lord_Howe`, a slot at minute 0 can then be 90 real minutes from the one before.

Zones are normalized, so `UTC`, `Z` and `+00:00` are the same zone. Interval schedules ignore time zones.

## Conformance corpus

[`conformance/cron-v1.json`](conformance/cron-v1.json) pins the dialect: schedules, zones, starting instants and the slots that must follow, including daylight saving time changes in both hemispheres, a 30-minute shift and a change at midnight, plus expressions that must be refused. `CronConformanceTest` runs it, and an SDK in another language should run it too, so that all of them create the same runs.

## How runs are made

The master server checks for due recurring jobs every `pollInterval` (one second by default). For each recurring job whose next run is due it:

1. works out the runs: one per slot from the next run up to now, each a SCHEDULED job due at its slot, so it is claimable at once;
2. stores them and the new next run in one atomic step (`RecurringJobStorage.scheduleRecurringRuns`).

**Exactly once per slot.** That step succeeds only if the recurring job is still at the version the master read, and storage keeps at most one run per recurring job id and slot, skipping a slot that has one: a primary key on `(recurring_job_id, slot)` in PostgreSQL, a hash of slots per recurring job in Redis, a map keyed by both in memory. Two servers that both believe they are the master for a moment, or a crash between the steps, still make one run per slot. A slot's run then runs at least once, like any job.

At most 100 runs per recurring job are made in one round; the rest follow in the next.

### Missed runs

A slot that came due less than the server's `missedRunThreshold` ago (one minute by default, or a master takeover if that is longer) is **late**: it gets its run. An older slot was **missed**, which happens only when no server was scheduling, for example while every server was down. Each recurring job's `MissedRunPolicy` decides about missed slots:

| Policy | After downtime |
|---|---|
| `RUN_ONCE` (default) | One run now, for the first missed slot, in place of every slot up to now. Its `milau.recurring-slot` is that first missed slot. |
| `SKIP` | No run for the missed slots. A slot within the threshold still runs. The next run is the next slot. |

`missedRunThreshold` must be longer than a master takeover (`serverTimeout` plus `heartbeatInterval` plus `pollInterval`, 26 seconds by default), so slots that fall due while the master changes are late rather than missed. Left unset, it defaults to one minute or the takeover time, whichever is longer; set explicitly to the takeover time or less, `build()` throws an `IllegalArgumentException`.

A recurring job that fails to schedule, for example because its stored schedule or time zone cannot be read by this server, is logged and retried next round; it does not hold up the other recurring jobs.

## Bulk enqueue

`JobClient.enqueueAll` creates many jobs in one storage call:

```java
List<JobId> ids = client.enqueueAll(
        users.stream().map(user -> new SendWelcomeEmail(user.id())).toList(),
        JobOptions.defaults().withQueue("emails"));
```

Every job is stored, or none is: a taken id throws `JobAlreadyExistsException` and stores nothing. It calls `JobStorage.createAll`, which the PostgreSQL provider implements with multi-row inserts of up to 500 jobs each, in one transaction; in a caller's transaction (`PostgresJobStorage.transactional`) it runs under a savepoint, so a failed batch leaves the rest of the transaction as it was. The Redis provider stores up to 500 jobs in one Lua script, and a larger batch in steps that stay invisible until one last script makes the whole batch visible at once.
