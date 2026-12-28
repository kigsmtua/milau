package io.github.kigsmtua.milau.core.server;

import io.github.kigsmtua.milau.core.client.JobContext;
import io.github.kigsmtua.milau.core.client.JobHandlerRegistry;
import io.github.kigsmtua.milau.core.client.JobOutput;
import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobConstraints;
import io.github.kigsmtua.milau.core.job.JobFailure;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.job.StateChange;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import io.github.kigsmtua.milau.core.lambda.JobActivator;
import io.github.kigsmtua.milau.core.lambda.MethodCall;
import io.github.kigsmtua.milau.core.lambda.MethodJobRunner;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import io.github.kigsmtua.milau.core.storage.ClaimRequest;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.JobNotFoundException;
import io.github.kigsmtua.milau.core.storage.JobVersionConflictException;
import io.github.kigsmtua.milau.core.storage.RecurringJobStorage;
import io.github.kigsmtua.milau.core.storage.ServerInfo;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.UnaryOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs jobs: claims them from storage, runs their handlers and stores the outcome.
 *
 * <pre>{@code
 * JobHandlerRegistry handlers = JobHandlerRegistry.builder()
 *         .register(SendWelcomeEmail.class, new SendWelcomeEmailHandler(mailer))
 *         .build();
 * try (BackgroundJobServer server = BackgroundJobServer.builder(storage, handlers)
 *         .queues("default", "emails")
 *         .workerCount(32)
 *         .build()
 *         .start()) {
 *     // jobs run until the server is closed
 * }
 * }</pre>
 *
 * <p>How it works:
 *
 * <ul>
 *   <li><b>Workers.</b> Every job runs on a virtual thread of its own. A {@link Semaphore} with
 *       {@code workerCount} permits limits how many run at once. One poller per queue claims as
 *       many jobs as there are free permits, with the storage's leased claim, and waits
 *       {@code pollInterval} whenever a queue runs dry.
 *   <li><b>Leases.</b> While a job runs the server renews its lease every third of
 *       {@code leaseDuration}. If storage refuses a renewal, or a fifth of the lease is left without
 *       a successful one (storage unreachable), the server stops treating the job as its own: it
 *       interrupts the handler and stores no failure, and another server claims the job once the
 *       lease has expired. A job therefore never runs on two servers at once while its lease is
 *       valid, as long as handlers stop when interrupted and the servers' clocks agree within a
 *       fifth of the lease.
 *   <li><b>Lambda jobs.</b> Jobs of type {@value MethodCall#JOB_TYPE}, made from a
 *       {@link io.github.kigsmtua.milau.core.client.JobLambda} or
 *       {@link io.github.kigsmtua.milau.core.client.IocJobLambda}, need no handler: the server calls the
 *       method they name, on an object its {@link JobActivator} supplies unless the method is static.
 *   <li><b>Outcome.</b> A handler that returns completes the job (SUCCEEDED). One that throws is a
 *       failed attempt: the {@link JobFilter}s decide between a retry and FAILED, and the default
 *       {@link RetryFilter} retries with exponential back-off until the job's
 *       {@code maxRetries} are used up. A job whose attempts are used up by crashed servers is failed
 *       when it is claimed again, so a job that crashes its server cannot loop forever.
 *   <li><b>Servers and the master.</b> Every {@code heartbeatInterval} the server records a
 *       heartbeat in storage and tries to take or keep the master lease. The one master forgets
 *       servers silent for {@code serverTimeout}, recovers orphaned jobs (PROCESSING jobs whose
 *       lease expired go back to ENQUEUED, or to FAILED if that was their last attempt), and deletes
 *       SUCCEEDED jobs older than {@code succeededRetention} and DELETED jobs older than
 *       {@code deletedRetention}. FAILED jobs are kept.
 *   <li><b>Recurring jobs.</b> On a {@link RecurringJobStorage}, the server registers the recurring
 *       jobs its handlers declare with {@link io.github.kigsmtua.milau.core.client.Recurring}, and
 *       those added with {@link Builder#recurringJobs} or {@link #addRecurringJobs}, when it
 *       starts, and the master makes the runs of due recurring jobs every {@code pollInterval}:
 *       exactly one run per slot, however many servers there are. Slots more than
 *       {@code missedRunThreshold} old were missed while no server was scheduling; each recurring
 *       job's {@link io.github.kigsmtua.milau.core.recurring.MissedRunPolicy} decides about them.
 *   <li><b>Shutdown.</b> {@link #close()} stops claiming, waits up to {@code shutdownTimeout} for
 *       running jobs, then interrupts the rest and releases them (back to ENQUEUED, without using up
 *       an attempt) so another server picks them up at once.
 * </ul>
 *
 * <p>A handler can read its job's id, attempt and labels from {@link JobContext#current()}, which the
 * server binds in a {@link ScopedValue} for the duration of the job. What the job writes to
 * {@link JobContext#logger()} and {@link JobContext#progress(long, long)} is stored in batches, about
 * twice a second, on a virtual thread of its own. Thread-safe.
 */
public final class BackgroundJobServer implements AutoCloseable {

    /** The {@link JobFailure#type()} of a job whose server stopped before it finished. */
    public static final String LEASE_EXPIRED_FAILURE = "milau.lease-expired";

    private static final Logger LOG = LoggerFactory.getLogger(BackgroundJobServer.class);

    /** How long interrupted jobs get to stop when the server shuts down. */
    private static final Duration STOP_GRACE = Duration.ofSeconds(5);

    /** The most jobs one claim takes. */
    private static final int MAX_CLAIM_BATCH = 100;

    /** How many orphan and retention batches one maintenance run handles at most. */
    private static final int MAINTENANCE_BATCHES = 10;
    private static final int MAINTENANCE_BATCH_SIZE = 100;
    private static final int PURGE_BATCH_SIZE = 1000;

    /** The longest a retry reason quotes the error message. */
    private static final int MAX_REASON_MESSAGE = 500;

    private static final Duration DEFAULT_MISSED_RUN_THRESHOLD = Duration.ofMinutes(1);

    private final JobStorage storage;
    private final JobHandlerRegistry handlers;
    private final JsonMapper jsonMapper;
    private final MethodJobRunner methodJobRunner;
    private final Clock clock;
    private final ServerInfo info;
    private final Duration pollInterval;
    private final Duration leaseDuration;
    private final Duration renewInterval;
    private final Duration renewRetryInterval;
    private final Duration leaseMargin;
    private final Duration heartbeatInterval;
    private final Duration serverTimeout;
    private final Duration shutdownTimeout;
    private final Duration succeededRetention;
    private final Duration deletedRetention;
    private final List<JobFilter> filters;
    private final int claimBatch;
    private final RecurringJobStorage recurringStorage;
    private final RecurringJobScheduler recurringScheduler;
    /** Declared recurring jobs not yet stored; retried until they are. */
    private final ConcurrentLinkedQueue<RecurringJobDefinition> unregistered;

    private final Semaphore permits;
    private final ConcurrentHashMap<JobId, RunningJob> running = new ConcurrentHashMap<>();
    private final CountDownLatch stopClaiming = new CountDownLatch(1);
    private final CountDownLatch stopServices = new CountDownLatch(1);
    private final CountDownLatch stopped = new CountDownLatch(1);
    private final ReentrantLock lifecycleLock = new ReentrantLock();
    private final ExecutorService workers;
    private final ExecutorService services;
    private final List<Future<?>> pollers = new ArrayList<>();
    private final LongAdder succeeded = new LongAdder();
    private final LongAdder retried = new LongAdder();
    private final LongAdder failed = new LongAdder();
    /** Written under {@link #lifecycleLock}. */
    private volatile ServerState lifecycle = ServerState.NEW;
    private volatile boolean paused;
    private volatile boolean master;

    private BackgroundJobServer(Builder builder) {
        this.storage = builder.storage;
        this.handlers = builder.handlers;
        this.jsonMapper = builder.jsonMapper == null ? new JacksonJsonMapper() : builder.jsonMapper;
        ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
        this.methodJobRunner = new MethodJobRunner(builder.jobActivator, jsonMapper,
                contextLoader == null ? BackgroundJobServer.class.getClassLoader() : contextLoader);
        this.clock = builder.clock;
        String name = builder.name == null ? defaultName() : builder.name;
        this.info = new ServerInfo(newServerId(name), name, builder.queues, builder.workerCount);
        this.pollInterval = builder.pollInterval;
        this.leaseDuration = builder.leaseDuration;
        this.renewInterval = leaseDuration.dividedBy(3);
        this.renewRetryInterval = leaseDuration.dividedBy(20);
        this.leaseMargin = leaseDuration.dividedBy(5);
        this.heartbeatInterval = builder.heartbeatInterval;
        this.serverTimeout = builder.serverTimeout == null
                ? heartbeatInterval.multipliedBy(4)
                : builder.serverTimeout;
        if (serverTimeout.compareTo(heartbeatInterval) <= 0) {
            throw new IllegalArgumentException("serverTimeout " + serverTimeout
                    + " must be longer than heartbeatInterval " + heartbeatInterval);
        }
        Duration takeover = serverTimeout.plus(heartbeatInterval).plus(pollInterval);
        Duration missedRunThreshold;
        if (builder.missedRunThreshold == null) {
            missedRunThreshold = takeover.compareTo(DEFAULT_MISSED_RUN_THRESHOLD) > 0
                    ? takeover : DEFAULT_MISSED_RUN_THRESHOLD;
        } else if (builder.missedRunThreshold.compareTo(takeover) <= 0) {
            throw new IllegalArgumentException("missedRunThreshold " + builder.missedRunThreshold
                    + " must be longer than a master takeover " + takeover
                    + " (serverTimeout plus heartbeatInterval plus pollInterval)");
        } else {
            missedRunThreshold = builder.missedRunThreshold;
        }
        this.shutdownTimeout = builder.shutdownTimeout;
        this.succeededRetention = builder.succeededRetention;
        this.deletedRetention = builder.deletedRetention;
        var allFilters = new ArrayList<JobFilter>();
        if (builder.retryFilter != null) {
            allFilters.add(builder.retryFilter);
        }
        allFilters.addAll(builder.filters);
        this.filters = List.copyOf(allFilters);
        this.claimBatch = Math.min(builder.workerCount, MAX_CLAIM_BATCH);
        this.permits = new Semaphore(builder.workerCount);
        var declared = new ArrayList<>(handlers.recurringJobs());
        declared.addAll(builder.recurringJobs);
        checkRecurringJobs(declared, storage);
        if (storage instanceof RecurringJobStorage recurring) {
            this.recurringStorage = recurring;
            this.recurringScheduler = new RecurringJobScheduler(recurring, clock, missedRunThreshold);
        } else {
            this.recurringStorage = null;
            this.recurringScheduler = null;
        }
        this.unregistered = new ConcurrentLinkedQueue<>(declared);
        this.workers = Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("milau-worker-", 0).factory());
        this.services = Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("milau-server-", 0).factory());
    }

    /**
     * Starts configuring a server.
     *
     * @param storage where jobs are claimed from and their outcome is stored
     * @param handlers the handlers for the job types this server runs
     * @return a builder with the defaults
     */
    public static Builder builder(JobStorage storage, JobHandlerRegistry handlers) {
        return new Builder(storage, handlers);
    }

    /**
     * Starts configuring a server without handlers, which runs only lambda jobs.
     *
     * @param storage where jobs are claimed from and their outcome is stored
     * @return a builder with the defaults
     */
    public static Builder builder(JobStorage storage) {
        return new Builder(storage, JobHandlerRegistry.builder().build());
    }

    /**
     * Returns what this server announces to storage. Its {@link ServerInfo#id()} is the owner of
     * every lease it holds.
     *
     * @return the server's id, name, queues and worker count
     */
    public ServerInfo info() {
        return info;
    }

    /**
     * Tells whether this server held the master lease at its latest heartbeat.
     *
     * @return {@code true} if this server is the master
     */
    public boolean isMaster() {
        return master;
    }

    /**
     * Returns how many jobs this server is running now.
     *
     * @return the number of running jobs
     */
    public int runningJobCount() {
        return running.size();
    }

    /**
     * Returns where this server is in its life. A paused server is {@link ServerState#RUNNING}; see
     * {@link #isPaused()}.
     *
     * @return the state
     */
    public ServerState state() {
        return lifecycle;
    }

    /**
     * Returns how many attempts this server has finished since it was created, by outcome.
     *
     * @return the counts so far
     */
    public ServerStatistics statistics() {
        return new ServerStatistics(succeeded.sum(), retried.sum(), failed.sum());
    }

    /**
     * Stops claiming jobs until {@link #resume()}. Running jobs go on, and so does a claim already
     * under way. The server keeps its heartbeat, and its work as the master if it is the master, so
     * recurring jobs are still scheduled and other servers run them. Pausing a server before it starts
     * makes it start paused. A pause is not stored: it ends with this server.
     */
    public void pause() {
        paused = true;
        LOG.info("Paused Milau server {}: it claims no more jobs until it is resumed", info.id());
    }

    /** Claims jobs again after {@link #pause()}, within one {@code pollInterval}. */
    public void resume() {
        paused = false;
        LOG.info("Resumed Milau server {}", info.id());
    }

    /**
     * Tells whether the server is paused.
     *
     * @return {@code true} between {@link #pause()} and {@link #resume()}
     */
    public boolean isPaused() {
        return paused;
    }

    /**
     * Adds recurring jobs for the server to register when it starts, as
     * {@link Builder#recurringJobs} does, for an IoC integration that finds them only once the server
     * is built: after every bean exists, for example.
     *
     * @param definitions the recurring jobs; their ids must differ from each other and from those
     *     the server already declares
     * @throws IllegalStateException if the server was started or closed
     * @throws IllegalArgumentException if two recurring jobs have the same id, or storage cannot keep
     *     recurring jobs
     */
    public void addRecurringJobs(Collection<RecurringJobDefinition> definitions) {
        lifecycleLock.lock();
        try {
            if (lifecycle != ServerState.NEW) {
                throw new IllegalStateException("server " + info.id() + " was already started");
            }
            var all = new ArrayList<>(unregistered);
            for (RecurringJobDefinition definition : definitions) {
                all.add(Objects.requireNonNull(definition, "definition"));
            }
            checkRecurringJobs(all, storage);
            unregistered.addAll(all.subList(unregistered.size(), all.size()));
        } finally {
            lifecycleLock.unlock();
        }
    }

    /**
     * Starts the server: its first heartbeat, then claiming and running jobs on every queue.
     *
     * @return this server
     * @throws IllegalStateException if the server was started before
     */
    public BackgroundJobServer start() {
        lifecycleLock.lock();
        try {
            if (lifecycle != ServerState.NEW) {
                throw new IllegalStateException("server " + info.id() + " was already started");
            }
            lifecycle = ServerState.RUNNING;
            LOG.info("Starting Milau server {} on queues {} with {} workers",
                    info.id(), info.queues(), info.workerCount());
            heartbeat();
            if (recurringScheduler != null) {
                registerRecurringJobs();
            }
            services.execute(this::heartbeatLoop);
            services.execute(this::watchLeases);
            if (recurringScheduler != null) {
                services.execute(this::scheduleRecurringJobs);
            }
            for (String queue : info.queues()) {
                pollers.add(services.submit(() -> poll(queue)));
            }
            return this;
        } finally {
            lifecycleLock.unlock();
        }
    }

    /**
     * Shuts the server down gracefully: it stops claiming, waits up to {@code shutdownTimeout} for
     * the running jobs, interrupts any still running and releases their leases so another server
     * picks them up, then gives up the master lease and forgets itself in storage. Called while
     * another thread is closing the server, it waits until that shutdown is complete, so whatever
     * closes after it, such as storage, never closes under a running shutdown. Called on a server
     * already closed, or never started, it returns at once.
     */
    @Override
    public void close() {
        boolean owner;
        lifecycleLock.lock();
        try {
            if (lifecycle == ServerState.NEW) {
                lifecycle = ServerState.STOPPED;
                workers.shutdownNow();
                services.shutdownNow();
                stopped.countDown();
            }
            owner = lifecycle == ServerState.RUNNING;
            if (owner) {
                lifecycle = ServerState.STOPPING;
            }
        } finally {
            lifecycleLock.unlock();
        }
        if (!owner) {
            try {
                stopped.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return;
        }
        LOG.info("Stopping Milau server {}: {} jobs running", info.id(), running.size());
        try {
            shutDown();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOG.warn("Interrupted while stopping Milau server {}; stopping at once", info.id());
        } finally {
            workers.shutdownNow();
            services.shutdownNow();
            lifecycleLock.lock();
            try {
                lifecycle = ServerState.STOPPED;
            } finally {
                lifecycleLock.unlock();
            }
            stopped.countDown();
        }
    }

    private void shutDown() throws InterruptedException {
        stopClaiming.countDown();
        for (Future<?> poller : pollers) {
            try {
                // A poller in the middle of a claim finishes it, and starts what it claimed.
                poller.get(Math.max(1, shutdownTimeout.toMillis()), TimeUnit.MILLISECONDS);
            } catch (ExecutionException | TimeoutException e) {
                LOG.warn("A poller of Milau server {} did not stop cleanly", info.id(), e);
            }
        }
        workers.shutdown();
        if (!workers.awaitTermination(shutdownTimeout.toNanos(), TimeUnit.NANOSECONDS)) {
            LOG.info("Milau server {}: {} jobs still running after {}; interrupting them and releasing "
                    + "their leases", info.id(), running.size(), shutdownTimeout);
            running.values().forEach(RunningJob::stop);
            if (!workers.awaitTermination(STOP_GRACE.toNanos(), TimeUnit.NANOSECONDS)) {
                LOG.warn("Milau server {}: {} jobs ignored the interrupt; their leases expire and another "
                        + "server runs them again", info.id(), running.size());
                running.values().forEach(RunningJob::lose);
            }
        }
        stopServices.countDown();
        services.shutdown();
        if (!services.awaitTermination(STOP_GRACE.toNanos(), TimeUnit.NANOSECONDS)) {
            LOG.warn("Milau server {}: background threads did not stop in {}", info.id(), STOP_GRACE);
        }
        try {
            storage.releaseMaster(info.id());
            storage.removeServer(info.id());
        } catch (RuntimeException e) {
            LOG.warn("Milau server {} could not sign off from storage; the master forgets it after {}",
                    info.id(), serverTimeout, e);
        }
        master = false;
        LOG.info("Stopped Milau server {}", info.id());
    }

    // ---------------------------------------------------------------- claiming

    private void poll(String queue) {
        while (stopClaiming.getCount() > 0) {
            int acquired;
            try {
                if (!permits.tryAcquire(pollInterval.toNanos(), TimeUnit.NANOSECONDS)) {
                    continue;
                }
            } catch (InterruptedException e) {
                return;
            }
            acquired = 1;
            while (acquired < claimBatch && permits.tryAcquire()) {
                acquired++;
            }
            List<Job> claimed = List.of();
            long sentAt = System.nanoTime();
            try {
                if (!paused && stopClaiming.getCount() > 0) {
                    claimed = storage.claim(new ClaimRequest(queue, info.id(), acquired, leaseDuration));
                }
            } catch (RuntimeException e) {
                LOG.warn("Milau server {} could not claim jobs from queue {}; trying again in {}",
                        info.id(), queue, pollInterval, e);
            }
            permits.release(acquired - claimed.size());
            for (Job job : claimed) {
                launch(new RunningJob(job, sentAt, leaseDuration, leaseMargin));
            }
            if (claimed.size() < acquired && pause(stopClaiming, pollInterval)) {
                return;
            }
        }
    }

    private void launch(RunningJob job) {
        running.put(job.job().id(), job);
        try {
            workers.execute(() -> execute(job));
        } catch (RejectedExecutionException e) {
            // Only after a forced shutdown; the lease expires and another server runs the job.
            running.remove(job.job().id(), job);
            permits.release();
        }
    }

    // ---------------------------------------------------------------- running a job

    private void execute(RunningJob running) {
        try {
            services.execute(() -> keepLease(running));
        } catch (RejectedExecutionException e) {
            // Shutting down at once; the job is not started and its lease expires.
            finishRun(running);
            return;
        }
        try {
            Job job = running.job();
            if (previousAttemptLostItsLease(job) && job.attempt() - 1 > job.maxRetries()) {
                // The job's last allowed attempt ended with its server; do not start another.
                JobFailure failure = leaseExpired(job.attempt() - 1, "it was the job's last attempt");
                settle(running, stored -> storage.fail(stored, failure), "fail", failed);
                return;
            }
            var output = new JobOutputBuffer(storage, job, clock, services);
            Throwable failure = runHandler(running, job, output);
            output.close();
            settle(running, failure);
            if (!running.isLost()) {
                output.finish();
            }
        } finally {
            finishRun(running);
        }
    }

    private void finishRun(RunningJob job) {
        job.finish();
        running.remove(job.job().id(), job);
        permits.release();
    }

    /** Runs the filters and the handler with the job's context bound, and returns any failure. */
    private Throwable runHandler(RunningJob running, Job job, JobOutput output) {
        JobContext context = JobContext.of(job).withOutput(output);
        running.enterHandler();
        try {
            Throwable failure = null;
            try {
                context.call(() -> {
                    for (JobFilter filter : filters) {
                        filter.beforeRun(job);
                    }
                    if (MethodCall.JOB_TYPE.equals(job.type())) {
                        methodJobRunner.run(job);
                    } else {
                        JobHandlerRegistry.Registration<?> registration = handlers.find(job.type())
                                .orElseThrow(() -> new IllegalStateException(
                                        "no handler is registered for job type " + job.type()));
                        registration.run(job, context, jsonMapper);
                    }
                    return null;
                });
            } catch (Exception | Error e) {
                failure = e;
            }
            Throwable outcome = failure;
            context.call(() -> {
                for (JobFilter filter : filters) {
                    try {
                        filter.afterRun(job, outcome);
                    } catch (RuntimeException e) {
                        LOG.warn("Job filter {} failed after job {}", filter, job.id(), e);
                    }
                }
                return null;
            });
            return failure;
        } finally {
            running.leaveHandler();
        }
    }

    private void settle(RunningJob running, Throwable failure) {
        Job job = running.job();
        if (failure == null) {
            settle(running, storage::complete, "complete", succeeded);
        } else if (running.isLost()) {
            LOG.info("Job {} attempt {} stopped after this server lost its lease; it runs again elsewhere",
                    job.id(), job.attempt());
        } else if (running.isStopped()) {
            settle(running, stored -> storage.release(stored, "server " + info.id() + " shut down"),
                    "release", null);
        } else {
            switch (decide(job, failure)) {
                case FailureDecision.Retry retry -> {
                    LOG.info("Job {} attempt {} failed; retrying in {}", job.id(), job.attempt(),
                            retry.delay(), failure);
                    String reason = "retry after attempt " + job.attempt() + " failed: " + describe(failure);
                    settle(running, stored -> storage.reschedule(
                            stored, clock.instant().plus(retry.delay()), reason), "retry", retried);
                }
                case FailureDecision.Fail _ -> {
                    LOG.warn("Job {} failed on attempt {}; no retries left", job.id(), job.attempt(), failure);
                    JobFailure recorded = JobFailure.of(failure);
                    settle(running, stored -> storage.fail(stored, recorded), "fail", failed);
                }
            }
        }
    }

    /** Stores the outcome with {@code write}, and counts it with {@code counter}, if any, once stored. */
    private void settle(RunningJob running, UnaryOperator<Job> write, String what, LongAdder counter) {
        RunningJob.Settlement settlement = running.settle(write, renewRetryInterval, new RunningJob.OutcomeLog() {
            @Override
            public void refused(Job job, RuntimeException cause) {
                LOG.info("Could not {} job {}: it changed under this server ({})", what, job.id(),
                        cause.getMessage());
            }

            @Override
            public void unreachable(Job job, RuntimeException cause) {
                LOG.warn("Could not {} job {}: storage unreachable; trying again", what, job.id(), cause);
            }
        });
        if (settlement == RunningJob.Settlement.STORED && counter != null) {
            counter.increment();
        }
        if (settlement == RunningJob.Settlement.ABANDONED) {
            LOG.warn("Gave up trying to {} job {}: its lease ran out; it runs again after the lease expires",
                    what, running.job().id());
        }
    }

    private FailureDecision decide(Job job, Throwable failure) {
        FailureDecision decision = FailureDecision.fail();
        for (JobFilter filter : filters) {
            try {
                decision = Objects.requireNonNull(filter.onFailure(job, failure, decision),
                        () -> "decision of " + filter);
            } catch (RuntimeException e) {
                LOG.warn("Job filter {} failed deciding about job {}", filter, job.id(), e);
            }
        }
        return decision;
    }

    // ---------------------------------------------------------------- leases

    /** Renews a running job's lease until the job is done or ownership is lost. */
    private void keepLease(RunningJob job) {
        Duration wait = renewInterval;
        try {
            while (!job.awaitFinish(wait) && stopServices.getCount() > 0) {
                try {
                    if (!job.renew(storage)) {
                        return;
                    }
                    wait = renewInterval;
                } catch (RunningJob.LeaseLostException e) {
                    LOG.warn("Job {} was taken away from server {} ({}); stopping it", job.job().id(),
                            info.id(), e.getMessage());
                    return;
                } catch (RuntimeException e) {
                    LOG.warn("Could not renew the lease of job {}; trying again", job.job().id(), e);
                    wait = renewRetryInterval;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Gives up every running job whose lease may run out before it can be renewed. */
    private void watchLeases() {
        Duration tick = clamp(leaseMargin.dividedBy(4), Duration.ofMillis(10), Duration.ofSeconds(1));
        do {
            long now = System.nanoTime();
            for (RunningJob job : running.values()) {
                if (!job.isSettled() && !job.isLost() && now - job.abandonAt() >= 0) {
                    LOG.warn("Server {} could not renew the lease of job {} in time; stopping it so another "
                            + "server can run it", info.id(), job.job().id());
                    job.lose();
                }
            }
        } while (!pause(stopServices, tick));
    }

    // ---------------------------------------------------------------- heartbeat and maintenance

    private void heartbeatLoop() {
        while (!pause(stopServices, heartbeatInterval)) {
            heartbeat();
        }
    }

    private void heartbeat() {
        try {
            storage.heartbeat(info);
        } catch (RuntimeException e) {
            LOG.warn("Milau server {} could not record its heartbeat", info.id(), e);
        }
        boolean wasMaster = master;
        try {
            master = storage.acquireMaster(info.id(), serverTimeout);
        } catch (RuntimeException e) {
            master = false;
            LOG.warn("Milau server {} could not reach storage for the master lease", info.id(), e);
        }
        if (master != wasMaster) {
            LOG.info("Milau server {} {} the master", info.id(), master ? "is now" : "is no longer");
        }
        if (master) {
            maintain();
        }
    }

    /** The master's work: forget silent servers, recover orphaned jobs, apply retention. */
    private void maintain() {
        try {
            int forgotten = storage.removeServersSilentFor(serverTimeout);
            if (forgotten > 0) {
                LOG.info("Forgot {} Milau servers silent for {}", forgotten, serverTimeout);
            }
            recoverOrphans();
            purge(JobState.SUCCEEDED, succeededRetention);
            purge(JobState.DELETED, deletedRetention);
        } catch (RuntimeException e) {
            LOG.warn("Milau master {} could not finish maintenance; trying again in {}",
                    info.id(), heartbeatInterval, e);
        }
    }

    private void purge(JobState state, Duration retention) {
        for (int batch = 0; batch < MAINTENANCE_BATCHES; batch++) {
            int purged = storage.purge(state, retention, PURGE_BATCH_SIZE);
            if (purged > 0) {
                LOG.debug("Deleted {} {} jobs older than {}", purged, state, retention);
            }
            if (purged < PURGE_BATCH_SIZE) {
                return;
            }
        }
    }

    private void recoverOrphans() {
        for (int batch = 0; batch < MAINTENANCE_BATCHES; batch++) {
            List<Job> orphans = storage.findExpiredLeases(MAINTENANCE_BATCH_SIZE);
            for (Job orphan : orphans) {
                recover(orphan);
            }
            if (orphans.size() < MAINTENANCE_BATCH_SIZE) {
                return;
            }
        }
    }

    private void recover(Job orphan) {
        String owner = orphan.lease().owner();
        try {
            if (orphan.attempt() > orphan.maxRetries()) {
                storage.fail(orphan, leaseExpired(orphan.attempt(), "it was the job's last attempt"));
                LOG.warn("Job {} failed: server {} stopped during its last attempt", orphan.id(), owner);
            } else {
                storage.enqueue(orphan, Job.REASON_LEASE_EXPIRED + ": attempt " + orphan.attempt() + " on server " + owner
                        + " stopped before it finished");
                LOG.info("Recovered job {}: server {} stopped during attempt {}", orphan.id(), owner,
                        orphan.attempt());
            }
        } catch (JobVersionConflictException | JobNotFoundException | IllegalStateException e) {
            // Claimed, renewed or finished since it was read; nothing to recover.
            LOG.debug("Job {} changed before it could be recovered", orphan.id(), e);
        }
    }

    // ---------------------------------------------------------------- recurring jobs

    /** Checks that the server's recurring jobs have unique ids and that storage can keep them. */
    private static void checkRecurringJobs(List<RecurringJobDefinition> declared, JobStorage storage) {
        var ids = new HashSet<String>();
        for (RecurringJobDefinition definition : declared) {
            if (!ids.add(definition.id())) {
                throw new IllegalArgumentException("recurring job id " + definition.id() + " is declared twice");
            }
        }
        if (!declared.isEmpty() && !(storage instanceof RecurringJobStorage)) {
            throw new IllegalArgumentException("the server declares recurring jobs "
                    + declared.stream().map(RecurringJobDefinition::id).toList() + ", but storage "
                    + storage.getClass().getName() + " does not implement " + RecurringJobStorage.class.getName());
        }
    }

    /** Stores the declared recurring jobs not yet stored, then, on the master, makes due runs. */
    private void scheduleRecurringJobs() {
        do {
            registerRecurringJobs();
            if (master) {
                try {
                    int created = recurringScheduler.scheduleDue();
                    if (created > 0) {
                        LOG.debug("Milau master {} created {} runs of recurring jobs", info.id(), created);
                    }
                } catch (RuntimeException e) {
                    LOG.warn("Milau master {} could not schedule recurring jobs; trying again in {}",
                            info.id(), pollInterval, e);
                }
            }
        } while (!pause(stopClaiming, pollInterval));
    }

    private void registerRecurringJobs() {
        for (RecurringJobDefinition definition = unregistered.peek(); definition != null;
                definition = unregistered.peek()) {
            try {
                recurringStorage.saveRecurringJob(definition);
                unregistered.remove(definition);
                LOG.info("Milau server {} registered recurring job {} ({})", info.id(), definition.id(),
                        definition.schedule());
            } catch (RuntimeException e) {
                LOG.warn("Milau server {} could not register recurring job {}; trying again in {}",
                        info.id(), definition.id(), pollInterval, e);
                return;
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    /**
     * Tells whether the attempt before the job's current one ended because its lease expired: its
     * history ends PROCESSING, ENQUEUED for an expired lease (by a claim or by the master's
     * recovery), PROCESSING.
     */
    private static boolean previousAttemptLostItsLease(Job job) {
        List<StateChange> history = job.history();
        int size = history.size();
        return size >= 3
                && history.get(size - 3) instanceof StateChange.Processing
                && history.get(size - 2) instanceof StateChange.Enqueued requeued
                && requeued.reason().startsWith(Job.REASON_LEASE_EXPIRED);
    }

    private static JobFailure leaseExpired(int attempt, String why) {
        return new JobFailure(LEASE_EXPIRED_FAILURE,
                "attempt " + attempt + " lost its lease: the server running it stopped before the job "
                        + "finished, and " + why,
                "");
    }

    private static String describe(Throwable failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) {
            return failure.getClass().getName();
        }
        if (message.length() > MAX_REASON_MESSAGE) {
            message = message.substring(0, MAX_REASON_MESSAGE) + "...";
        }
        return failure.getClass().getName() + ": " + message;
    }

    /** Waits up to {@code timeout} or until {@code signal} fires; returns {@code true} if it fired. */
    private static boolean pause(CountDownLatch signal, Duration timeout) {
        try {
            return signal.await(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return true;
        }
    }

    private static Duration clamp(Duration value, Duration min, Duration max) {
        return value.compareTo(min) < 0 ? min : value.compareTo(max) > 0 ? max : value;
    }

    private static String defaultName() {
        String host = System.getenv("HOSTNAME");
        if (host == null || host.isBlank()) {
            host = System.getenv("COMPUTERNAME");
        }
        if (host == null || host.isBlank()) {
            host = "milau";
        }
        return host.strip() + "-" + ProcessHandle.current().pid();
    }

    /** A unique id that starts with the name, short enough to be a lease owner. */
    private static String newServerId(String name) {
        int maxPrefix = 64;
        String prefix = name.codePointCount(0, name.length()) > maxPrefix
                ? name.substring(0, name.offsetByCodePoints(0, maxPrefix))
                : name;
        byte[] random = new byte[6];
        ThreadLocalRandom.current().nextBytes(random);
        return prefix + "/" + HexFormat.of().formatHex(random);
    }

    // ---------------------------------------------------------------- builder

    /** Configures a {@link BackgroundJobServer}. Not thread-safe. */
    public static final class Builder {

        private final JobStorage storage;
        private final JobHandlerRegistry handlers;
        private List<String> queues = List.of(JobConstraints.DEFAULT_QUEUE);
        private int workerCount = Runtime.getRuntime().availableProcessors() * 8;
        private Duration pollInterval = Duration.ofSeconds(1);
        private Duration leaseDuration = Duration.ofSeconds(30);
        private Duration heartbeatInterval = Duration.ofSeconds(5);
        private Duration serverTimeout;
        private Duration shutdownTimeout = Duration.ofSeconds(30);
        private Duration succeededRetention = Duration.ofHours(36);
        private Duration deletedRetention = Duration.ofHours(36);
        private Duration missedRunThreshold;
        private RetryFilter retryFilter = RetryFilter.defaults();
        private final List<JobFilter> filters = new ArrayList<>();
        private final List<RecurringJobDefinition> recurringJobs = new ArrayList<>();
        private JsonMapper jsonMapper;
        private JobActivator jobActivator = JobActivator.noArgConstructor();
        private Clock clock = Clock.systemUTC();
        private String name;

        private Builder(JobStorage storage, JobHandlerRegistry handlers) {
            this.storage = Objects.requireNonNull(storage, "storage");
            this.handlers = Objects.requireNonNull(handlers, "handlers");
        }

        /**
         * Sets the queues to claim jobs from. Default the {@code default} queue only.
         *
         * @param newQueues one or more queue names
         * @return this builder
         */
        public Builder queues(String... newQueues) {
            return queues(Arrays.asList(newQueues));
        }

        /**
         * Sets the queues to claim jobs from. Default the {@code default} queue only.
         *
         * @param newQueues one or more queue names
         * @return this builder
         */
        public Builder queues(Collection<String> newQueues) {
            List<String> copy = List.copyOf(newQueues);
            if (copy.isEmpty()) {
                throw new IllegalArgumentException("a server claims from at least one queue");
            }
            copy.forEach(JobConstraints::requireQueue);
            this.queues = copy;
            return this;
        }

        /**
         * Sets how many jobs run at once. Each runs on a virtual thread of its own. Default eight per
         * available processor.
         *
         * @param newWorkerCount at least 1
         * @return this builder
         */
        public Builder workerCount(int newWorkerCount) {
            if (newWorkerCount < 1) {
                throw new IllegalArgumentException("workerCount must be at least 1, got " + newWorkerCount);
            }
            this.workerCount = newWorkerCount;
            return this;
        }

        /**
         * Sets how long a queue's poller waits after the queue ran dry. Default one second.
         *
         * @param newPollInterval positive
         * @return this builder
         */
        public Builder pollInterval(Duration newPollInterval) {
            this.pollInterval = positive(newPollInterval, "pollInterval");
            return this;
        }

        /**
         * Sets how long a claim or a renewal keeps a job from other servers. The server renews the
         * lease every third of it, and gives a job up when a fifth is left without a successful
         * renewal. A crashed server's jobs run again once their lease expires. Default 30 seconds.
         *
         * @param newLeaseDuration at least 100 milliseconds
         * @return this builder
         */
        public Builder leaseDuration(Duration newLeaseDuration) {
            positive(newLeaseDuration, "leaseDuration");
            if (newLeaseDuration.compareTo(Duration.ofMillis(100)) < 0) {
                throw new IllegalArgumentException("leaseDuration must be at least 100ms: " + newLeaseDuration);
            }
            this.leaseDuration = newLeaseDuration;
            return this;
        }

        /**
         * Sets how often the server records its heartbeat and takes or keeps the master lease; the
         * master also runs its maintenance this often. Default five seconds.
         *
         * @param newHeartbeatInterval positive
         * @return this builder
         */
        public Builder heartbeatInterval(Duration newHeartbeatInterval) {
            this.heartbeatInterval = positive(newHeartbeatInterval, "heartbeatInterval");
            return this;
        }

        /**
         * Sets how long a server may go without a heartbeat before the master forgets it. It is also
         * the master lease, so a new master takes over this long after the old one stopped. Default
         * four heartbeat intervals.
         *
         * @param newServerTimeout longer than the heartbeat interval
         * @return this builder
         */
        public Builder serverTimeout(Duration newServerTimeout) {
            this.serverTimeout = positive(newServerTimeout, "serverTimeout");
            return this;
        }

        /**
         * Sets how long {@link BackgroundJobServer#close()} waits for running jobs before it
         * interrupts them and releases their leases. Default 30 seconds.
         *
         * @param newShutdownTimeout not negative
         * @return this builder
         */
        public Builder shutdownTimeout(Duration newShutdownTimeout) {
            this.shutdownTimeout = notNegative(newShutdownTimeout, "shutdownTimeout");
            return this;
        }

        /**
         * Sets how long SUCCEEDED jobs are kept before the master deletes them. FAILED jobs are kept
         * until someone deletes or retries them. Default 36 hours.
         *
         * @param newSucceededRetention not negative
         * @return this builder
         */
        public Builder succeededRetention(Duration newSucceededRetention) {
            this.succeededRetention = notNegative(newSucceededRetention, "succeededRetention");
            return this;
        }

        /**
         * Sets how long DELETED jobs are kept, restorable, before the master removes them for good.
         * Default 36 hours.
         *
         * @param newDeletedRetention not negative
         * @return this builder
         */
        public Builder deletedRetention(Duration newDeletedRetention) {
            this.deletedRetention = notNegative(newDeletedRetention, "deletedRetention");
            return this;
        }

        /**
         * Sets how late a recurring job's slot may be scheduled before it counts as missed. A slot
         * that came due less than this ago gets its run, however late; an older one was missed while
         * no server was scheduling, and the recurring job's
         * {@link io.github.kigsmtua.milau.core.recurring.MissedRunPolicy} decides about it. It must be
         * longer than a master takeover, {@code serverTimeout} plus {@code heartbeatInterval} plus
         * {@code pollInterval}, so slots that fall due while the master changes are late rather than
         * missed; {@link #build()} rejects a shorter one. Default one minute, or the takeover time if
         * that is longer.
         *
         * @param newMissedRunThreshold longer than a master takeover
         * @return this builder
         */
        public Builder missedRunThreshold(Duration newMissedRunThreshold) {
            this.missedRunThreshold = positive(newMissedRunThreshold, "missedRunThreshold");
            return this;
        }

        /**
         * Sets the retry policy, which decides about a failed attempt before the other filters.
         * Default {@link RetryFilter#defaults()}.
         *
         * @param newRetryFilter the retry policy
         * @return this builder
         */
        public Builder retryFilter(RetryFilter newRetryFilter) {
            this.retryFilter = Objects.requireNonNull(newRetryFilter, "retryFilter");
            return this;
        }

        /**
         * Turns retries off: a failed attempt fails the job, unless a filter added with
         * {@link #filter} decides otherwise.
         *
         * @return this builder
         */
        public Builder withoutRetries() {
            this.retryFilter = null;
            return this;
        }

        /**
         * Adds a job filter. Filters run in the order they are added, after the retry filter.
         *
         * @param filter the filter
         * @return this builder
         */
        public Builder filter(JobFilter filter) {
            this.filters.add(Objects.requireNonNull(filter, "filter"));
            return this;
        }

        /**
         * Adds recurring jobs for the server to register when it starts, after those its handlers
         * declare with {@link io.github.kigsmtua.milau.core.client.Recurring}, and in the same way: if
         * storage is unreachable, the server keeps trying. An IoC integration uses it for the methods
         * annotated with {@code Recurring}; see
         * {@link io.github.kigsmtua.milau.core.client.RecurringDeclarations}.
         *
         * @param definitions the recurring jobs; their ids must differ from each other and from those
         *     the handlers declare
         * @return this builder
         */
        public Builder recurringJobs(Collection<RecurringJobDefinition> definitions) {
            for (RecurringJobDefinition definition : definitions) {
                this.recurringJobs.add(Objects.requireNonNull(definition, "definition"));
            }
            return this;
        }

        /**
         * Sets what supplies the objects lambda jobs call their methods on, such as an IoC container's
         * bean lookup. Default {@link JobActivator#noArgConstructor()}, a new instance per run.
         *
         * @param newJobActivator the activator
         * @return this builder
         */
        public Builder jobActivator(JobActivator newJobActivator) {
            this.jobActivator = Objects.requireNonNull(newJobActivator, "jobActivator");
            return this;
        }

        /**
         * Sets the JSON mapper that reads a job's args into its request class, and a lambda job's
         * arguments into its method's parameter types. Default {@link JacksonJsonMapper}.
         *
         * @param newJsonMapper the mapper
         * @return this builder
         */
        public Builder jsonMapper(JsonMapper newJsonMapper) {
            this.jsonMapper = Objects.requireNonNull(newJsonMapper, "jsonMapper");
            return this;
        }

        /**
         * Sets the clock that dates retries and log lines and decides which recurring jobs are due. Default the
         * system UTC clock. Everything else is timed by storage's clock, or by the monotonic clock for
         * leases.
         *
         * @param newClock the clock
         * @return this builder
         */
        public Builder clock(Clock newClock) {
            this.clock = Objects.requireNonNull(newClock, "clock");
            return this;
        }

        /**
         * Sets the server's name, shown to people. The server's id is the name plus a random suffix.
         * Default the host name and process id.
         *
         * @param newName the name
         * @return this builder
         */
        public Builder name(String newName) {
            this.name = JobConstraints.requireName(newName);
            return this;
        }

        /**
         * Creates the server. Call {@link BackgroundJobServer#start()} to start it.
         *
         * @return the server, not yet started
         * @throws IllegalArgumentException if {@code serverTimeout} is not longer than
         *     {@code heartbeatInterval}, {@code missedRunThreshold} is not longer than a master
         *     takeover, two recurring jobs have the same id, or the server declares recurring jobs and
         *     storage cannot keep them
         */
        public BackgroundJobServer build() {
            return new BackgroundJobServer(this);
        }

        private static Duration positive(Duration duration, String what) {
            Objects.requireNonNull(duration, what);
            if (duration.isNegative() || duration.isZero()) {
                throw new IllegalArgumentException(what + " must be positive: " + duration);
            }
            return duration;
        }

        private static Duration notNegative(Duration duration, String what) {
            Objects.requireNonNull(duration, what);
            if (duration.isNegative()) {
                throw new IllegalArgumentException(what + " must not be negative: " + duration);
            }
            return duration;
        }
    }
}
