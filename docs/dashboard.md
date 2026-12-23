# Dashboard

`milau-dashboard` is a web dashboard for Milau jobs: a single-page UI and the JSON REST API behind it, with server-sent events for live updates. It runs on the JDK's built-in HTTP server, so it needs no web framework, and every request runs on its own virtual thread.

```java
try (MilauDashboard dashboard = MilauDashboard.builder(storage)  // any JobStorage
        .port(8000)                                                // default 8000
        .basicAuth("admin", System.getenv("MILAU_DASHBOARD_PASSWORD"))
        .build()
        .start()) {
    System.out.println("Dashboard on " + dashboard.uri());
    ...
}
```

Start it next to a `BackgroundJobServer` in your application, or in a process of its own that only has the storage. With a `RecurringJobStorage`, such as every provider Milau ships, it also shows recurring jobs.

To try it, `./gradlew :milau-dashboard:demo` starts it on http://localhost:8000 over in-memory storage, with two servers and a producer making jobs that succeed, fail, wait and recur.

![The overview: live counts per state, a chart of enqueued and processing jobs, servers and the next recurring runs](images/dashboard-overview.webp)

## Pages

| Page | What it shows | What it does |
|---|---|---|
| Overview | How many jobs each state holds, live; enqueued and processing jobs over the last minutes; the servers; the next recurring runs | |
| Jobs | The jobs in one state, newest or oldest first, 20, 50 or 100 a page. Scheduled jobs show when they are due, processing jobs their worker, failed jobs their error | Requeue (retry) and delete the selected jobs |
| Job | Its [progress and log](job-logs.md), live while it runs; its details, arguments and metadata, the failure with its stack trace, and every state it has been in, with the time spent in each | Requeue (retry) or delete it |
| Recurring jobs | Each recurring job's schedule, time zone, next run, queue and missed-run policy | Trigger a run now; delete it |
| Servers | Each background job server's queues, workers, uptime and last heartbeat | |

![A running job: its progress, details, arguments and log](images/dashboard-job-running.webp)

![A failed job: its error, details, arguments, log and state history](images/dashboard-job.webp)

![Processing jobs in the dark theme](images/dashboard-jobs-dark.webp)

The UI updates itself: the counts arrive as server-sent events, and the open page reloads its list when a count it shows changes. A job's page also follows the job itself: its progress bar moves and new log lines appear as the job writes them. It has a light and a dark theme, and works on small screens. Its URLs use the fragment (`#/jobs/FAILED`), so a page can be bookmarked and the dashboard works under any path.

## Options

| Builder method | Default | What it does |
|---|---|---|
| `host(String)` | `127.0.0.1` | The address to listen on. The default lets only the local machine in; `0.0.0.0` listens on every interface. |
| `port(int)` | `8000` | The port; `0` lets the system pick one, which `port()` returns. |
| `contextPath(String)` | `/` | The path the dashboard is served under, such as `/milau/` behind a reverse proxy that forwards that path. |
| `basicAuth(String, String)` | none | Requires HTTP basic authentication with this username and password, for the UI and the API. |
| `allowedHosts(String...)` | none | Host names, without a port, that the dashboard answers for without basic authentication besides `localhost`, `127.0.0.1`, `[::1]` and the address it listens on, such as the `Host` a reverse proxy on the same machine forwards. Ignored with basic authentication. |
| `readOnly(boolean)` | `false` | Refuses every change. The UI hides the actions. |
| `liveUpdateInterval(Duration)` | 2 s | How often the counts, and a job whose page is open, are read while a browser has the dashboard open. |
| `jsonMapper(JsonMapper)` | `JacksonJsonMapper` | Writes the API's JSON and reads job arguments. |
| `clock(Clock)` | system clock | Stamps the overview and triggered runs. |

`MilauDashboard.api()` returns the same API as a Java object, `DashboardApi`, which a framework integration can serve its own way.

## Security

- **Only the local machine by default.** The dashboard listens on `127.0.0.1` without authentication, and anyone who reaches it can requeue and delete jobs. It logs a warning when it listens on another address without authentication.
- **Host check without authentication.** Without basic authentication the dashboard answers only requests whose `Host` header names `localhost`, `127.0.0.1`, `[::1]`, the address the dashboard listens on unless that is every interface, or one of the `allowedHosts`, on any port; an IP address matches in any of its written forms, and refuses the rest with HTTP 421 and a JSON error. This stops DNS rebinding: a web page whose own host name is made to resolve to `127.0.0.1` would otherwise be same-origin with the dashboard and could read and change jobs through the visitor's browser. To reach an unauthenticated dashboard by another name, such as through a reverse proxy that forwards its own `Host`, list that name in `allowedHosts`. With basic authentication every host is answered, since the browser sends the credentials only to the origin they were given for.
- **Basic authentication** guards the UI and the API with one username and password. The check takes the same time however much of the credentials match. Basic authentication sends the password with every request, so serve the dashboard over TLS, through a reverse proxy, when it is reached over a network.
- **Read-only mode** refuses every change with HTTP 403, whoever asks.
- **Cross-site requests.** Every request that changes something must carry the `X-Milau-Dashboard` header. A browser adds a custom header to a request for another site only after a CORS preflight, which the dashboard never grants, so another site cannot use a signed-in user's browser to change jobs.
- **Headers.** Every response carries a `Content-Security-Policy` that allows only the dashboard's own scripts, styles and connections and forbids framing, and `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY` and `Referrer-Policy: no-referrer`.
- **Audit.** A change records who made it in the job's history, such as `requeued from the dashboard by admin`.

## REST API, version 1

Every path is under `<context path>api/v1/`. Answers are JSON, with times as ISO-8601 UTC instants. A refused request answers with `{"status": 404, "error": "no job 01..."}` and the status:

| Status | When |
|---|---|
| 400 | A malformed request, such as a job id that is not a UUIDv7 or a page size over 1000 |
| 401 | Basic authentication is on and the credentials are missing or wrong |
| 403 | The dashboard is read-only, or a change came without the `X-Milau-Dashboard` header |
| 404 | No such job, recurring job or path; or recurring jobs asked of a storage that keeps none |
| 405 | A method the path does not take; the `Allow` header lists the ones it does |
| 409 | The job's state does not allow the change, such as requeueing a PROCESSING job, or the job kept changing while the change was tried |
| 421 | Basic authentication is off and the `Host` header names a host the dashboard does not answer for; see [security](#security) |

| Method and path | Answer |
|---|---|
| `GET info` | `{apiVersion, readOnly, recurringJobs, user}`: whether the dashboard is read-only, whether the storage keeps recurring jobs, and the signed-in user or `null` |
| `GET overview` | `{at, jobs: {SCHEDULED: n, ENQUEUED: n, ...}, servers, recurringJobs}`; `recurringJobs` is `null` when the storage keeps none |
| `GET jobs?state=FAILED&offset=0&limit=20&order=newest` | One page of the jobs in a state: `{state, order, offset, limit, total, items}`. `state` is required; `order` is `newest` (the default) or `oldest`, by creation; `limit` is 1 to 1000, default 20 |
| `GET jobs/{id}` | The job's detail: `{job, args, metadata, version, leaseExpiresAt, progress, history, canRequeue, canDelete}`. `progress` is `{done, total, percent, at}`, or `null` if the latest run reported none or the job is `SCHEDULED` or `ENQUEUED` |
| `GET jobs/{id}/log?after=0&limit=1000` | The job's log, oldest line first: `{jobId, lines}`, each line `{sequence, attempt, at, level, message}`. `after` skips the lines up to that sequence; `limit` is 1 to 1000, default 1000, which is every line a job keeps |
| `POST jobs/{id}/requeue` | Moves a SCHEDULED, SUCCEEDED, FAILED or DELETED job to ENQUEUED and answers its detail |
| `DELETE jobs/{id}` | Moves a job that is not DELETED to DELETED and answers its detail. A PROCESSING job's server stops it at its next lease renewal |
| `POST jobs/requeue`, `POST jobs/delete` | The same for 1 to 1000 jobs, with body `{"ids": ["01...", ...]}`. Answers `{changed, refused, results}`, one `{id, ok, state, error}` per id; one refused job does not stop the others |
| `GET recurring-jobs?offset=0&limit=20` | One page of the recurring jobs, by id: `{offset, limit, total, items}` |
| `GET recurring-jobs/{id}` | One recurring job: `{id, name, type, queue, scheduleKind, schedule, zone, nextRunAt, missedRunPolicy, labels, maxRetries, args, createdAt, updatedAt}` |
| `POST recurring-jobs/{id}/trigger` | Creates an ENQUEUED run now, outside the schedule: `{recurringJobId, jobId}` |
| `DELETE recurring-jobs/{id}` | Deletes the recurring job; runs already made are kept. Answers 204 |
| `GET servers` | The background job servers: `[{id, name, queues, workerCount, firstHeartbeatAt, lastHeartbeatAt}]` |
| `GET events?job={id}&after=0` | Server-sent events, below. Both parameters are optional |

A job in a list is `{id, name, type, queue, state, labels, attempt, maxRetries, createdAt, updatedAt, scheduledAt, owner, failure, recurringJobId}`, where `updatedAt` is when it entered its state, `scheduledAt` is set for a SCHEDULED job, `owner` for a PROCESSING job, and `failure` (`{type, message}`) for a FAILED job. A history entry is `{state, at, reason, scheduledAt, owner, attempt, failure}`, with the fields its state has, as in [job states](job-states.md); its `failure` has `details`, the stack trace.

```sh
curl -u admin:secret 'http://localhost:8000/api/v1/jobs?state=FAILED&limit=5'
curl -u admin:secret -X POST -H 'X-Milau-Dashboard: 1' http://localhost:8000/api/v1/jobs/01a2.../requeue
```

### Live updates

`GET events` is a `text/event-stream`. It sends an `overview` event at once, then one each time a count changes; the data is the same JSON as `GET overview`. While nothing changes it sends a comment every 15 seconds, so proxies keep the stream open.

```
retry: 3000

event: overview
data: {"at":"2026-12-21T12:46:22.606203Z","jobs":{"SCHEDULED":7,"ENQUEUED":43,...},"servers":2,"recurringJobs":4}
```

With `?job={id}`, the stream also follows that job. It sends a `job` event at once, then one each time the job changes, reports progress or logs. `lines` holds the log lines since the previous event, starting after line `after`. The event's id is the last line sent, so a browser that reconnects continues from there. An unknown job sends no `job` events.

```
id: 15
event: job
data: {"id":"01a2...","state":"PROCESSING","version":2,"progress":{"done":2750,"total":12480,"percent":22,"at":"..."},"lines":[{"sequence":15,"attempt":1,"at":"...","level":"INFO","message":"..."}]}
```

Each stream that follows a job reads it at least once per `liveUpdateInterval`, or every 15 seconds if the interval is longer.

However many browsers listen, the dashboard reads the counts once per `liveUpdateInterval`, on one virtual thread, and not at all while nobody listens. The counts are read in parallel, one virtual thread per state. Behind nginx, the stream's `X-Accel-Buffering: no` header turns off buffering for it.

## Building the UI

The UI is React and TypeScript in `milau-dashboard/src/main/frontend`, built with Vite. The Gradle build downloads its own Node.js, type-checks and builds the UI, and packs it into the jar, so building Milau needs no Node.js installed and running the dashboard needs no Node.js at all. To work on the UI with hot reload, start the demo and, in the frontend directory, `npm run dev`; it proxies the API to the dashboard on port 8000, or to the URL in `MILAU_DASHBOARD_URL`.
