# Benchmarks

How fast Milau creates and runs jobs on each storage, measured by the load harness in [`milau-benchmarks`](https://github.com/kigsmtua/milau/tree/master/milau-benchmarks). The numbers describe one laptop. Use them to see how the storages and settings behave, and run the harness on your own hardware before you plan capacity.

## Running them

```sh
./gradlew :milau-benchmarks:benchmark
```

This takes about 15 minutes and needs Docker. PostgreSQL and Redis start in throwaway [Testcontainers](https://testcontainers.com/) containers; the harness cannot be pointed at an existing server, because it empties what it measures. It prints the tables below and writes them to `milau-benchmarks/build/benchmark-results/results.md`, with every iteration in `results.csv`.

`build`, `test` and CI never run the benchmarks. CI only compiles the harness and tests it with a tiny in-memory run. The **Benchmarks** workflow in GitHub Actions runs them when started by hand.

Close other programs first: a build running at the same time skews the results. Options are passed as `-Pbenchmark.<option>=<value>`, and lists are separated by commas:

| Option | Default | What it does |
|---|---|---|
| `storages` | `memory,postgres,redis,redis-everysec` | The storages to measure. `redis` syncs to disk on every write, `redis-everysec` once a second. |
| `producers` | `1,8,32` | How many virtual threads call `enqueue` at once. |
| `workers` | `8,32,128` | The server's `workerCount`. |
| `iterations` | `5` | Measured iterations of each throughput measurement. |
| `enqueueMillis` | `2000` | How long one enqueue iteration lasts. |
| `enqueueLimit` | `300000` | The most jobs one enqueue iteration creates. In-memory storage reaches it before the time is up. |
| `backlog` | `5000` | How many jobs one processing iteration runs. |
| `jobMillis` | `10` | How long a job of the second processing workload sleeps. |
| `rate` | `200` | Jobs enqueued per second while measuring latency. |
| `latencyWarmupMillis`, `latencyMillis` | `2000`, `10000` | How long jobs arrive before latency counts, and while it counts. |
| `pollMillis` | `1000,50` | The server's `pollInterval`. The first is the server's default. |

## Method

One JVM holds the producers and a single `BackgroundJobServer`. Every producer and every job runs on a virtual thread. The containers run on the same machine, so clients, server and database compete for its processors.

- **Enqueue throughput.** Producers call `JobClient.enqueue` in a loop, each waiting for one call to return before the next. `enqueueAll` is one producer creating 500 jobs per call. Call times are taken over all iterations.
- **Processing throughput.** A backlog is stored first, then a server starts. The clock runs from just before the server starts until storage has every job as `SUCCEEDED`. The *no-op* job does nothing, so it shows Milau's own overhead. The *10 ms* job sleeps, standing in for I/O. Its ceiling is `workers / 10 ms`, which no server can exceed.
- **Latency.** Jobs that do nothing arrive at a steady 200 per second, and the server is otherwise idle. Latency runs from when a job was *due* to be enqueued until its handler starts, so it includes the `enqueue` call, and a stall counts against every job it delays.

Each throughput measurement runs one iteration to warm up, which is thrown away, then five that count. The tables give their median and range. Each latency row is one run of 2,000 jobs after a warm-up. Every iteration starts on an empty storage and after a garbage collection. Afterwards the harness checks that every job is in storage in the right state and that each ran exactly once, and stops if not.

Server options not named here have their [defaults](background-job-server.md#options).

## Environment

Measured on 2026-12-28, on the code of commit `42f2b3a`.

| | |
|---|---|
| CPU | Apple M3 Pro, 12 processors |
| Memory | 18.0 GiB |
| Operating system | Mac OS X 15.6 aarch64 |
| Java | OpenJDK 64-Bit Server VM 25.0.5.1+2-LTS, heap 4.0 GiB |
| Load average before each run | 2.7 to 3.3 |
| In-memory | `InMemoryJobStorage` in the benchmark's JVM |
| Docker | 29.2.1 on Docker Desktop, 12 processors, 15.1 GiB |
| PostgreSQL | PostgreSQL 18.7 (`postgres:18-alpine`), `fsync=on`, `synchronous_commit=on`, `shared_buffers=128MB`; HikariCP pool of 32 |
| Redis, fsync always | Redis 8.12.2 (`redis:8-alpine`), `appendonly yes`, `appendfsync always`; Jedis pool of 32 |
| Redis, fsync every second | Redis 8.12.2 (`redis:8-alpine`), `appendonly yes`, `appendfsync everysec`; Jedis pool of 32 |

The results below come from one invocation per storage, each started once no other build or test was running on the machine. What else ran was sampled every five seconds; one Redis run was thrown away and repeated because another program used the processors. It was still a laptop in use: desktop programs took about one of the 12 processors throughout, and other, mostly idle containers shared Docker's virtual machine.

## Results

### Enqueue throughput

| Storage | Call | Producers | Jobs/s | Range | Call p50 (ms) | Call p99 (ms) |
|---|---|---:|---:|---:|---:|---:|
| In-memory | `enqueue` | 1 | 1,440,000 | 1,180,000 – 1,460,000 | 0.001 | 0.002 |
| In-memory | `enqueue` | 8 | 2,380,000 | 2,260,000 – 2,460,000 | 0.001 | 0.068 |
| In-memory | `enqueue` | 32 | 2,400,000 | 2,370,000 – 2,450,000 | 0.001 | 0.4 |
| In-memory | `enqueueAll` | 1 | 1,460,000 | 1,220,000 – 1,510,000 | 0.3 | 0.8 |
| PostgreSQL | `enqueue` | 1 | 2,980 | 2,790 – 3,090 | 0.3 | 0.6 |
| PostgreSQL | `enqueue` | 8 | 9,170 | 8,580 – 10,400 | 0.8 | 2.2 |
| PostgreSQL | `enqueue` | 32 | 13,200 | 12,300 – 14,600 | 2.2 | 5.9 |
| PostgreSQL | `enqueueAll` | 1 | 39,400 | 32,300 – 41,900 | 12.9 | 23.6 |
| Redis, fsync always | `enqueue` | 1 | 1,350 | 1,150 – 1,520 | 0.7 | 2.8 |
| Redis, fsync always | `enqueue` | 8 | 6,580 | 6,550 – 8,110 | 1.0 | 5.4 |
| Redis, fsync always | `enqueue` | 32 | 19,100 | 17,700 – 19,800 | 1.5 | 3.3 |
| Redis, fsync always | `enqueueAll` | 1 | 41,300 | 38,400 – 45,000 | 11.6 | 21.5 |
| Redis, fsync every second | `enqueue` | 1 | 6,940 | 6,890 – 7,390 | 0.1 | 0.2 |
| Redis, fsync every second | `enqueue` | 8 | 25,000 | 23,800 – 25,900 | 0.3 | 0.6 |
| Redis, fsync every second | `enqueue` | 32 | 35,900 | 24,900 – 39,500 | 0.8 | 3.2 |
| Redis, fsync every second | `enqueueAll` | 1 | 41,100 | 37,700 – 45,700 | 11.6 | 27.3 |

- With PostgreSQL, and with Redis syncing every write, every call waits for a sync to disk. Several producers wait at the same time, so throughput rises with their number.
- `enqueueAll` creates jobs 13 times faster than single calls from one producer on PostgreSQL, and 31 times faster on Redis with `appendfsync always`.
- `appendfsync everysec` is about 5 times faster than `always` for one producer and about twice as fast for 32. It buys that speed with [weaker durability](storage-redis.md#durability-configure-redis-for-it).

### Processing throughput

| Storage | Job | Workers | Jobs/s | Range | Ceiling |
|---|---|---:|---:|---:|---:|
| In-memory | no-op | 8 | 6,320 | 6,010 – 6,480 | – |
| In-memory | no-op | 32 | 24,400 | 23,900 – 25,000 | – |
| In-memory | no-op | 128 | 92,300 | 90,600 – 93,600 | – |
| In-memory | 10 ms | 8 | 556 | 548 – 565 | 800 |
| In-memory | 10 ms | 32 | 2,260 | 2,130 – 2,720 | 3,200 |
| In-memory | 10 ms | 128 | 9,020 | 8,770 – 9,210 | 12,800 |
| PostgreSQL | no-op | 8 | 4,050 | 3,840 – 4,290 | – |
| PostgreSQL | no-op | 32 | 6,680 | 5,800 – 7,470 | – |
| PostgreSQL | no-op | 128 | 8,290 | 6,880 – 8,610 | – |
| PostgreSQL | 10 ms | 8 | 556 | 548 – 565 | 800 |
| PostgreSQL | 10 ms | 32 | 1,860 | 1,800 – 1,940 | 3,200 |
| PostgreSQL | 10 ms | 128 | 4,030 | 3,690 – 4,540 | 12,800 |
| Redis, fsync always | no-op | 8 | 1,860 | 1,670 – 2,010 | – |
| Redis, fsync always | no-op | 32 | 5,330 | 4,680 – 5,800 | – |
| Redis, fsync always | no-op | 128 | 6,330 | 6,230 – 8,190 | – |
| Redis, fsync always | 10 ms | 8 | 465 | 452 – 503 | 800 |
| Redis, fsync always | 10 ms | 32 | 1,940 | 1,690 – 2,020 | 3,200 |
| Redis, fsync always | 10 ms | 128 | 4,410 | 4,020 – 5,650 | 12,800 |
| Redis, fsync every second | no-op | 8 | 6,430 | 6,110 – 6,540 | – |
| Redis, fsync every second | no-op | 32 | 11,700 | 7,930 – 13,300 | – |
| Redis, fsync every second | no-op | 128 | 15,400 | 12,500 – 16,900 | – |
| Redis, fsync every second | 10 ms | 8 | 485 | 480 – 493 | 800 |
| Redis, fsync every second | 10 ms | 32 | 2,060 | 1,960 – 2,200 | 3,200 |
| Redis, fsync every second | 10 ms | 128 | 8,220 | 7,390 – 8,620 | 12,800 |

- **The 10 ms job's ceiling is optimistic on this machine.** A 10 ms `Thread.sleep` on a virtual thread took 13.4 to 13.8 ms on average here, measured separately. That puts the reachable ceiling near 590, 2,350 and 9,400 jobs per second, and in-memory storage gets to about 95% of it.
- **Every job costs at least one storage write to finish it, and shares another to claim it.** A worker is taken until its job's outcome is stored. PostgreSQL and Redis with `appendfsync always` fall furthest behind the ceiling at 128 workers, where jobs this short ask for the most writes per second. Longer jobs ask for fewer from the same number of workers.
- **In-memory storage slows down as jobs pile up.** A claim looks at every job it holds, finished ones included. A server with few workers takes few jobs per claim and so makes more claims, which is the likely reason that no-op jobs run so much slower with 8 workers than with 128. The numbers hold for a backlog of 5,000 only. This storage is meant for tests and development.
- **The in-memory and PostgreSQL rows for the 10 ms job with 8 workers come from separate runs.** They are the same only after rounding: the medians are 555.6 and 556.0.

### Latency from enqueue to start

| Storage | Poll interval | Workers | p50 (ms) | p95 (ms) | p99 (ms) | Max (ms) |
|---|---:|---:|---:|---:|---:|---:|
| In-memory | 1000 ms | 8 | 512 | 955 | 995 | 1007 |
| In-memory | 1000 ms | 32 | 505 | 953 | 993 | 1003 |
| In-memory | 1000 ms | 128 | 504 | 954 | 994 | 1004 |
| In-memory | 50 ms | 8 | 27.3 | 51.6 | 54.1 | 55.9 |
| In-memory | 50 ms | 32 | 28.6 | 52.6 | 55.8 | 58.0 |
| In-memory | 50 ms | 128 | 28.3 | 52.5 | 55.5 | 58.1 |
| PostgreSQL | 1000 ms | 8 | 507 | 967 | 1001 | 1013 |
| PostgreSQL | 1000 ms | 32 | 524 | 967 | 1007 | 1024 |
| PostgreSQL | 1000 ms | 128 | 533 | 980 | 1020 | 1054 |
| PostgreSQL | 50 ms | 8 | 28.8 | 56.0 | 60.9 | 66.3 |
| PostgreSQL | 50 ms | 32 | 35.2 | 60.7 | 66.1 | 85.3 |
| PostgreSQL | 50 ms | 128 | 35.6 | 61.2 | 65.8 | 73.3 |
| Redis, fsync always | 1000 ms | 8 | 510 | 961 | 996 | 1009 |
| Redis, fsync always | 1000 ms | 32 | 501 | 963 | 1003 | 1021 |
| Redis, fsync always | 1000 ms | 128 | 529 | 974 | 1013 | 1033 |
| Redis, fsync always | 50 ms | 8 | 28.1 | 54.9 | 58.0 | 91.8 |
| Redis, fsync always | 50 ms | 32 | 31.3 | 55.8 | 60.0 | 67.8 |
| Redis, fsync always | 50 ms | 128 | 32.0 | 56.4 | 61.2 | 69.7 |
| Redis, fsync every second | 1000 ms | 8 | 518 | 961 | 996 | 1011 |
| Redis, fsync every second | 1000 ms | 32 | 531 | 959 | 999 | 1012 |
| Redis, fsync every second | 1000 ms | 128 | 523 | 968 | 1008 | 1031 |
| Redis, fsync every second | 50 ms | 8 | 26.3 | 53.6 | 56.3 | 63.9 |
| Redis, fsync every second | 50 ms | 32 | 31.4 | 55.7 | 59.0 | 64.6 |
| Redis, fsync every second | 50 ms | 128 | 31.5 | 55.8 | 60.0 | 71.4 |

- **On a lightly loaded server, latency is the poll interval.** A server that finds its queue empty waits `pollInterval` before it looks again, so a job waits between nothing and one whole interval, half of it on average. The storage and the worker count hardly matter.
- Shorten `pollInterval` when jobs must start sooner. The price is more claims on an idle queue: up to 20 a second per queue and server at 50 ms, against 1 at the default.

## Reading the numbers

- They cover one server node. Several nodes share one database, and this harness does not measure how throughput grows with them.
- Docker on macOS runs in a virtual machine, and its virtual disk syncs differently from a server's disk. Results that wait for an fsync depend on it most.
- The network between client and database is the loopback interface plus Docker's port forwarding. A real network adds its round trip to every storage call.
- PostgreSQL and Redis run with their images' default configuration, apart from the Redis settings shown under [environment](#environment). Neither is tuned.
- Both connection pools have 32 connections, whatever the number of producers or workers.
- Ranges of 20% and more between iterations are common here. Do not read meaning into smaller differences.
