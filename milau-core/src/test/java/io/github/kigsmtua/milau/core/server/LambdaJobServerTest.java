package io.github.kigsmtua.milau.core.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kigsmtua.milau.core.client.JobClient;
import io.github.kigsmtua.milau.core.client.JobContext;
import io.github.kigsmtua.milau.core.client.JobOptions;
import io.github.kigsmtua.milau.core.client.RecurringJobClient;
import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobConstraints;
import io.github.kigsmtua.milau.core.job.JobDescriptor;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.job.StateChange;
import io.github.kigsmtua.milau.core.lambda.MethodCall;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** A background job server running lambda jobs end to end. */
class LambdaJobServerTest {

    /** What the services below were called with, across instances. */
    static final ConcurrentLinkedQueue<String> CALLS = new ConcurrentLinkedQueue<>();

    /** A service the default activator creates. */
    public static class Reports {

        public void rebuild(String region, int days) {
            CALLS.add("rebuild " + region + " " + days);
        }

        public void whoAmI() {
            JobContext context = JobContext.current().orElseThrow();
            CALLS.add("attempt " + context.attempt() + " of " + context.name());
        }

        public void broken(String reason) throws IOException {
            throw new IOException(reason);
        }

        public static void purge(long olderThanDays) {
            CALLS.add("purge " + olderThanDays);
        }
    }

    /** A service only an activator can supply. */
    public interface Mailer {

        void send(String to);
    }

    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    private final InMemoryJobStorage storage = new InMemoryJobStorage();
    private final JobClient client = new JobClient(storage);
    private final List<BackgroundJobServer> servers = new ArrayList<>();

    @AfterEach
    void closeServers() {
        servers.forEach(BackgroundJobServer::close);
        CALLS.clear();
    }

    @Test
    void runsLambdaJobsWithoutHandlers() {
        start(server());
        Reports reports = new Reports();
        String region = "ke";
        int days = 7;

        List<JobId> ids = List.of(
                client.enqueue(() -> reports.rebuild(region, days)),
                client.enqueue(Reports.class, r -> r.rebuild("ug", 1)),
                client.enqueue(() -> Reports.purge(30)),
                client.enqueue(reports::whoAmI, JobOptions.defaults().withName("who")));

        awaitState(ids, JobState.SUCCEEDED);
        assertThat(CALLS).containsExactlyInAnyOrder("rebuild ke 7", "rebuild ug 1", "purge 30", "attempt 1 of who");
    }

    @Test
    void theActivatorSuppliesTheService() {
        var sent = new ConcurrentLinkedQueue<String>();
        Mailer mailer = sent::add;
        start(server().jobActivator(type -> type == Mailer.class ? mailer : type.getConstructor().newInstance()));
        String to = "ada@example.com";

        JobId viaService = client.enqueue(Mailer.class, m -> m.send(to));

        awaitState(List.of(viaService), JobState.SUCCEEDED);
        assertThat(sent).containsExactly("ada@example.com");
    }

    @Test
    void theMethodsExceptionFailsTheAttempt() {
        start(server().withoutRetries());
        Reports reports = new Reports();

        JobId id = client.enqueue(() -> reports.broken("disk full"));

        awaitState(List.of(id), JobState.FAILED);
        var failed = (StateChange.Failed) storage.find(id).orElseThrow().current();
        assertThat(failed.failure().type()).isEqualTo(IOException.class.getName());
        assertThat(failed.failure().message()).isEqualTo("disk full");
    }

    @Test
    void aJobWhoseMethodIsGoneFailsWithTheReason() {
        start(server().withoutRetries());
        String args = "{\"handler\":\"" + Reports.class.getName() + "#renamed(int)\","
                + "\"argumentTypes\":[\"int\"],\"arguments\":[1]}";
        Job job = storage.create(Job.enqueued(new JobDescriptor(JobId.newId(), MethodCall.JOB_TYPE,
                JobConstraints.DEFAULT_QUEUE, "renamed", args, List.of(), Map.of(), 0, Instant.now())));

        awaitState(List.of(job.id()), JobState.FAILED);
        var failed = (StateChange.Failed) storage.find(job.id()).orElseThrow().current();
        assertThat(failed.failure().type()).isEqualTo(IllegalStateException.class.getName());
        assertThat(failed.failure().message()).contains("there is no method " + Reports.class.getName()
                + "#renamed(int): was it renamed or removed after the job was created?");
    }

    @Test
    void recurringLambdaJobsRun() {
        start(server());
        var recurring = new RecurringJobClient(storage);
        int days = 90;
        recurring.createOrUpdate("purge", Schedule.every(Duration.ofDays(1)), () -> Reports.purge(days));

        JobId run = recurring.trigger("purge");

        awaitState(List.of(run), JobState.SUCCEEDED);
        assertThat(CALLS).containsExactly("purge 90");
    }

    private BackgroundJobServer.Builder server() {
        return BackgroundJobServer.builder(storage)
                .workerCount(4)
                .pollInterval(Duration.ofMillis(20))
                .heartbeatInterval(Duration.ofMillis(100))
                .shutdownTimeout(Duration.ofSeconds(5));
    }

    private void start(BackgroundJobServer.Builder builder) {
        servers.add(builder.build().start());
    }

    private void awaitState(List<JobId> ids, JobState state) {
        await(() -> ids.stream().allMatch(id -> storage.find(id).orElseThrow().state() == state));
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() - deadline > 0) {
                throw new AssertionError("condition not met within " + TIMEOUT);
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }
}
