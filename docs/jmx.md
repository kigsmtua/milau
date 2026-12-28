# JMX

`milau-core` can show servers and storage as MBeans, for JConsole, VisualVM, `jmx_exporter` or any other JMX client. Nothing is registered until you ask for it:

```java
MilauJmx jmx = new MilauJmx();     // the platform MBean server
jmx.register(server);
jmx.register("jobs", storage);     // a name of your choice
// ...
jmx.close();                       // unregisters them
```

With Spring Boot, make it a bean; Spring closes it with the context:

```java
@Bean
MilauJmx milauJmx(BackgroundJobServer server, JobStorage storage) {
    var jmx = new MilauJmx();
    jmx.register(server);
    jmx.register("jobs", storage);
    return jmx;
}
```

## A server

`io.github.kigsmtua.milau:type=BackgroundJobServer,name="<server id>"`

| Attribute | What |
|---|---|
| `Id`, `Name`, `Queues`, `WorkerCount` | How the server was configured. |
| `State` | `NEW`, `RUNNING`, `STOPPING` or `STOPPED`. |
| `Paused` | Whether the server is [paused](background-job-server.md#pausing). |
| `Master` | Whether the server was the master at its latest heartbeat. |
| `RunningJobCount` | Jobs running now. |
| `SucceededCount`, `RetriedCount`, `FailedCount` | What this server's attempts led to since it was created. |

| Operation | What |
|---|---|
| `pause()` | Stops claiming jobs. Running jobs go on. |
| `resume()` | Claims jobs again. |

There is no operation to start or stop a server. A closed server cannot be started again, so one click would take the node out until its process restarts. `pause()` takes it out of work just as well and can be undone.

## A storage

`io.github.kigsmtua.milau:type=JobStorage,name="<name>"`

| Attribute | What |
|---|---|
| `ScheduledJobs`, `EnqueuedJobs`, `ProcessingJobs`, `SucceededJobs`, `FailedJobs`, `DeletedJobs` | Jobs in each state, from every server. |
| `Servers` | Background job servers registered. |

Reading an attribute never waits for storage. A read that finds the counts older than 15 seconds starts a refresh in the background and returns the previous counts, or `-1` before the first. `register(name, storage, refreshInterval)` changes the interval.
