package io.github.kigsmtua.milau.benchmarks;

import io.github.kigsmtua.milau.core.client.JobClient;
import io.github.kigsmtua.milau.core.client.JobHandlerRegistry;
import io.github.kigsmtua.milau.core.client.JobRequest;
import io.github.kigsmtua.milau.core.client.JobType;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.server.BackgroundJobServer;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.locks.LockSupport;

/**
 * One iteration of each measurement, on an empty storage. Every producer is a virtual thread, as is
 * every job. Each scenario checks in storage that no job was lost, and fails the run if one was, so a
 * number is only ever reported for work that was really done.
 */
final class Scenarios {

    /** How many jobs a bulk enqueue creates in one call. */
    static final int BULK_SIZE = 500;

    /** Far longer than any iteration takes; reaching it means that jobs were lost. */
    private static final Duration DEADLINE = Duration.ofMinutes(10);

    private Scenarios() {
    }

    /**
     * The job every scenario runs.
     *
     * @param index the job's place in the iteration
     * @param sleepMillis how long it sleeps, standing in for I/O; 0 for a job that does nothing
     */
    @JobType("benchmark.work")
    record Work(int index, long sleepMillis) implements JobRequest {
    }

    /**
     * Jobs created by several producers.
     *
     * @param jobsPerSecond jobs created per second, by all producers together
     * @param callMillis how long each {@code enqueue} call took
     */
    record Enqueued(double jobsPerSecond, double[] callMillis) {
    }

    /** Producers call {@code enqueue} in a loop until the time is up or the job limit is reached. */
    static Enqueued enqueue(JobStorage storage, int producers, Duration time, int limit) throws Exception {
        var client = new JobClient(storage);
        int quota = Math.max(1, limit / producers);
        return produce(storage, producers, 1, deadline -> {
            var calls = new ArrayList<Double>();
            while (calls.size() < quota && System.nanoTime() - deadline < 0) {
                long before = System.nanoTime();
                client.enqueue(new Work(calls.size(), 0));
                calls.add(millis(System.nanoTime() - before));
            }
            return calls;
        }, time);
    }

    /** One producer calls {@code enqueueAll} with {@value #BULK_SIZE} jobs at a time. */
    static Enqueued enqueueInBulk(JobStorage storage, Duration time, int limit) throws Exception {
        var client = new JobClient(storage);
        var batch = Collections.nCopies(BULK_SIZE, new Work(0, 0));
        int quota = Math.max(1, limit / BULK_SIZE);
        return produce(storage, 1, BULK_SIZE, deadline -> {
            var calls = new ArrayList<Double>();
            while (calls.size() < quota && System.nanoTime() - deadline < 0) {
                long before = System.nanoTime();
                client.enqueueAll(batch);
                calls.add(millis(System.nanoTime() - before));
            }
            return calls;
        }, time);
    }

    @FunctionalInterface
    private interface Producer {

        /** Enqueues until {@code deadline}, in {@link System#nanoTime()}, and returns each call's time. */
        List<Double> run(long deadline);
    }

    private static Enqueued produce(JobStorage storage, int producers, int jobsPerCall, Producer producer,
            Duration time) throws Exception {
        var go = new CountDownLatch(1);
        var calls = new ArrayList<Double>();
        long started;
        long ended;
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = new ArrayList<Future<List<Double>>>();
            var startedAt = new long[1];
            for (int i = 0; i < producers; i++) {
                results.add(threads.submit(() -> {
                    go.await();
                    return producer.run(startedAt[0] + time.toNanos());
                }));
            }
            startedAt[0] = System.nanoTime();
            started = startedAt[0];
            go.countDown();
            for (var result : results) {
                calls.addAll(get(result));
            }
            ended = System.nanoTime();
        }
        long jobs = (long) calls.size() * jobsPerCall;
        requireCount(storage, JobState.ENQUEUED, jobs);
        return new Enqueued(jobs / seconds(ended - started),
                calls.stream().mapToDouble(Double::doubleValue).toArray());
    }

    /**
     * Runs a backlog that was enqueued beforehand, and returns the jobs finished per second. The clock
     * runs from just before the server starts until storage has every job as SUCCEEDED.
     */
    static double process(JobStorage storage, int workers, int backlog, Duration jobTime) throws Exception {
        var requests = new ArrayList<Work>(backlog);
        for (int i = 0; i < backlog; i++) {
            requests.add(new Work(i, jobTime.toMillis()));
        }
        new JobClient(storage).enqueueAll(requests);

        var remaining = new CountDownLatch(backlog);
        var runs = new AtomicInteger();
        var handlers = JobHandlerRegistry.builder()
                .register(Work.class, (work, _) -> {
                    if (work.sleepMillis() > 0) {
                        Thread.sleep(work.sleepMillis());
                    }
                    runs.incrementAndGet();
                    remaining.countDown();
                })
                .build();
        long started = System.nanoTime();
        long ended;
        try (var _ = BackgroundJobServer.builder(storage, handlers).workerCount(workers).build().start()) {
            await(remaining);
            // The last handlers have returned; wait for their outcomes to be stored too.
            while (count(storage, JobState.SUCCEEDED) < backlog) {
                if (System.nanoTime() - started > DEADLINE.toNanos()) {
                    throw new TimeoutException("jobs did not succeed within " + DEADLINE);
                }
                Thread.sleep(1);
            }
            ended = System.nanoTime();
        }
        requireRunOnce(runs.get(), backlog);
        return backlog / seconds(ended - started);
    }

    /**
     * Enqueues jobs that do nothing at a steady rate and returns, in milliseconds, how long after its
     * due time each one's handler started. A job is timed from when it was due to be enqueued, not from
     * when it was, and each {@code enqueue} call has a virtual thread of its own. A stall therefore
     * counts against every job it delays, instead of pausing the arrivals (coordinated omission).
     */
    static double[] latency(JobStorage storage, int workers, Duration pollInterval, int rate, Duration warmup,
            Duration time) throws Exception {
        int warmupJobs = Math.toIntExact(rate * warmup.toMillis() / 1000);
        int jobs = warmupJobs + Math.max(1, Math.toIntExact(rate * time.toMillis() / 1000));
        var startedAt = new AtomicLongArray(jobs);
        var remaining = new CountDownLatch(jobs);
        var runs = new AtomicInteger();
        var handlers = JobHandlerRegistry.builder()
                .register(Work.class, (work, _) -> {
                    startedAt.set(work.index(), System.nanoTime());
                    runs.incrementAndGet();
                    remaining.countDown();
                })
                .build();
        var client = new JobClient(storage);
        long interval = TimeUnit.SECONDS.toNanos(1) / rate;
        long first;
        try (var _ = BackgroundJobServer.builder(storage, handlers)
                        .workerCount(workers)
                        .pollInterval(pollInterval)
                        .build()
                        .start();
                var producers = Executors.newVirtualThreadPerTaskExecutor()) {
            var calls = new ArrayList<Future<?>>(jobs);
            first = System.nanoTime();
            for (int i = 0; i < jobs; i++) {
                long due = first + i * interval;
                for (long wait = due - System.nanoTime(); wait > 0; wait = due - System.nanoTime()) {
                    LockSupport.parkNanos(wait);
                }
                var work = new Work(i, 0);
                calls.add(producers.submit(() -> client.enqueue(work)));
            }
            for (var call : calls) {
                get(call);
            }
            await(remaining);
        }
        requireRunOnce(runs.get(), jobs);
        requireCount(storage, JobState.SUCCEEDED, jobs);
        var latencies = new double[jobs - warmupJobs];
        for (int i = warmupJobs; i < jobs; i++) {
            latencies[i - warmupJobs] = millis(startedAt.get(i) - (first + i * interval));
        }
        return latencies;
    }

    private static long count(JobStorage storage, JobState state) {
        return storage.findByState(state, PageRequest.first(1)).total();
    }

    private static void requireCount(JobStorage storage, JobState state, long expected) {
        long actual = count(storage, state);
        if (actual != expected) {
            throw new IllegalStateException("expected " + expected + " jobs in " + state + ", found " + actual);
        }
    }

    private static void requireRunOnce(int runs, int jobs) {
        if (runs != jobs) {
            throw new IllegalStateException(jobs + " jobs ran " + runs + " times");
        }
    }

    private static void await(CountDownLatch latch) throws InterruptedException, TimeoutException {
        if (!latch.await(DEADLINE.toMillis(), TimeUnit.MILLISECONDS)) {
            throw new TimeoutException(latch.getCount() + " jobs did not run within " + DEADLINE);
        }
    }

    private static <T> T get(Future<T> future) throws Exception {
        try {
            return future.get();
        } catch (ExecutionException e) {
            throw new IllegalStateException("a producer failed", e.getCause());
        }
    }

    private static double seconds(long nanos) {
        return nanos / 1e9;
    }

    private static double millis(long nanos) {
        return nanos / 1e6;
    }
}
