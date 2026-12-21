package io.github.kigsmtua.milau.core.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.json.JobDescriptorJson;
import io.github.kigsmtua.milau.core.lambda.MethodCall;
import io.github.kigsmtua.milau.core.lambda.UnsupportedJobLambdaException;
import io.github.kigsmtua.milau.core.recurring.MissedRunPolicy;
import io.github.kigsmtua.milau.core.recurring.RecurringJob;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import io.github.kigsmtua.milau.testing.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;

/** Creating lambda jobs with {@link JobClient} and {@link RecurringJobClient}. */
class LambdaJobClientTest {

    /** A service the lambdas call. */
    static class Mailer {

        void sendWelcome(long userId, String locale) {
        }

        void sendDigest() {
        }

        static void purge(int days) {
        }
    }

    @JobType(MethodCall.JOB_TYPE)
    record Impostor() implements JobRequest {}

    private static final String MAILER = Mailer.class.getName();
    private static final Instant NOW = JobId.newId().timestamp().plusSeconds(60).truncatedTo(ChronoUnit.SECONDS);

    private final MutableClock clock = new MutableClock(NOW);
    private final InMemoryJobStorage storage = new InMemoryJobStorage(clock);
    private final JacksonJsonMapper jsonMapper = new JacksonJsonMapper();
    private final JobClient client = new JobClient(storage, jsonMapper, clock);
    private final RecurringJobClient recurring = new RecurringJobClient(storage, jsonMapper, clock);
    private final Mailer mailer = new Mailer();

    @Test
    void enqueueStoresAJvmMethodJobNamedAfterTheMethod() {
        long userId = 42;

        JobId id = client.enqueue(() -> mailer.sendWelcome(userId, "en-GB"));

        Job job = storage.find(id).orElseThrow();
        assertThat(job.state()).isEqualTo(JobState.ENQUEUED);
        assertThat(job.type()).isEqualTo("jvm:method");
        assertThat(job.name()).isEqualTo("LambdaJobClientTest$Mailer.sendWelcome");
        assertThat(job.queue()).isEqualTo("default");
        assertThat(job.maxRetries()).isEqualTo(10);
        assertThat(job.createdAt()).isEqualTo(NOW);
        assertThat(job.args()).isEqualTo("{\"handler\":\"" + MAILER + "#sendWelcome(long,java.lang.String)\","
                + "\"argumentTypes\":[\"long\",\"java.lang.String\"],\"arguments\":[42,\"en-GB\"]}");
    }

    @Test
    void theDescriptorIsPlainJson() {
        JobId id = client.enqueue(() -> Mailer.purge(30));

        String json = new JobDescriptorJson(jsonMapper).write(storage.find(id).orElseThrow().descriptor());

        assertThat(json).contains("\"type\":\"jvm:method\"")
                .contains("\"args\":{\"handler\":\"" + MAILER + "#purge(int)\",\"argumentTypes\":[\"int\"],"
                        + "\"arguments\":[30]}");
    }

    @Test
    void enqueueAppliesTheOptions() {
        JobOptions options = JobOptions.defaults().withQueue("emails").withName("Welcome 42").withLabels("lambda")
                .withMetadata("k", "v").withMaxRetries(2);

        Job job = storage.find(client.enqueue(() -> mailer.sendWelcome(42, "en"), options)).orElseThrow();

        assertThat(job.queue()).isEqualTo("emails");
        assertThat(job.name()).isEqualTo("Welcome 42");
        assertThat(job.labels()).containsExactly("lambda");
        assertThat(job.metadata()).containsEntry("k", "v");
        assertThat(job.maxRetries()).isEqualTo(2);
    }

    @Test
    void iocLambdasNameTheServiceWithAClassOrATypeWitness() {
        long userId = 7;
        String expected = "{\"handler\":\"" + MAILER + "#sendWelcome(long,java.lang.String)\","
                + "\"argumentTypes\":[\"long\",\"java.lang.String\"],\"arguments\":[7,\"sw\"]}";

        JobId withClass = client.enqueue(Mailer.class, m -> m.sendWelcome(userId, "sw"));
        JobId withWitness = client.<Mailer>enqueue(m -> m.sendWelcome(userId, "sw"));
        JobId withReference = client.enqueue(Mailer.class, Mailer::sendDigest,
                JobOptions.defaults().withQueue("digests"));

        assertThat(storage.find(withClass).orElseThrow().args()).isEqualTo(expected);
        assertThat(storage.find(withWitness).orElseThrow().args()).isEqualTo(expected);
        Job digest = storage.find(withReference).orElseThrow();
        assertThat(digest.args()).contains(MAILER + "#sendDigest()");
        assertThat(digest.queue()).isEqualTo("digests");
    }

    @Test
    void scheduleCreatesScheduledLambdaJobs() {
        Instant at = NOW.plus(Duration.ofHours(1));

        Job plain = storage.find(client.schedule(at, () -> Mailer.purge(1))).orElseThrow();
        Job withOptions = storage.find(client.schedule(at, mailer::sendDigest,
                JobOptions.defaults().withQueue("later"))).orElseThrow();
        Job ioc = storage.find(client.schedule(at, Mailer.class, m -> m.sendWelcome(1, "en"))).orElseThrow();
        Job witness = storage.find(client.<Mailer>schedule(at, m -> m.sendWelcome(2, "en"))).orElseThrow();
        Job iocWithOptions = storage.find(client.schedule(at, Mailer.class, Mailer::sendDigest,
                JobOptions.defaults().withName("digest"))).orElseThrow();

        for (Job job : new Job[] {plain, withOptions, ioc, witness, iocWithOptions}) {
            assertThat(job.state()).isEqualTo(JobState.SCHEDULED);
            assertThat(job.readyAt()).contains(at);
            assertThat(job.type()).isEqualTo(MethodCall.JOB_TYPE);
        }
        assertThat(withOptions.queue()).isEqualTo("later");
        assertThat(iocWithOptions.name()).isEqualTo("digest");
    }

    @Test
    void aRejectedLambdaStoresNothing() {
        String locale = "en";

        assertThatThrownBy(() -> client.enqueue(() -> mailer.sendWelcome(1, locale.toUpperCase(java.util.Locale.ROOT))))
                .isInstanceOf(UnsupportedJobLambdaException.class)
                .hasMessageContaining("a job lambda calls exactly one method");
        assertThat(storage.findByState(JobState.ENQUEUED, PageRequest.first(10)).total()).isZero();
    }

    @Test
    void theLambdaJobTypeIsReserved() {
        assertThatThrownBy(() -> client.enqueue(new Impostor()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("reserved for lambda jobs");
        assertThatThrownBy(() -> JobHandlerRegistry.builder().register(Impostor.class, (request, context) -> { }))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("reserved for lambda jobs");
    }

    @Test
    void recurringLambdaJobsStoreTheCallWithTheArgumentsOfNow() {
        int days = 30;
        Schedule hourly = Schedule.every(Duration.ofHours(1));

        RecurringJob stored = recurring.createOrUpdate("purge", hourly, () -> Mailer.purge(days));

        RecurringJobDefinition definition = stored.definition();
        assertThat(definition.type()).isEqualTo(MethodCall.JOB_TYPE);
        assertThat(definition.name()).isEqualTo("LambdaJobClientTest$Mailer.purge");
        assertThat(definition.args()).isEqualTo("{\"handler\":\"" + MAILER + "#purge(int)\","
                + "\"argumentTypes\":[\"int\"],\"arguments\":[30]}");
        assertThat(definition.missedRunPolicy()).isEqualTo(MissedRunPolicy.RUN_ONCE);
        assertThat(recurring.createOrUpdate("purge", hourly, () -> Mailer.purge(days))).isEqualTo(stored);
        Job run = storage.find(recurring.trigger("purge")).orElseThrow();
        assertThat(run.type()).isEqualTo(MethodCall.JOB_TYPE);
        assertThat(run.args()).isEqualTo(definition.args());
    }

    @Test
    void recurringLambdaJobsTakeOptionsPoliciesAndServices() {
        Schedule daily = Schedule.cron("@daily");
        JobOptions options = JobOptions.defaults().withQueue("mail").withMaxRetries(1);

        RecurringJob withOptions = recurring.createOrUpdate("digest", daily, mailer::sendDigest, options);
        RecurringJob withPolicy = recurring.createOrUpdate("digest.skip", daily, mailer::sendDigest, options,
                MissedRunPolicy.SKIP);
        RecurringJob ioc = recurring.createOrUpdate("welcome", daily, Mailer.class, m -> m.sendWelcome(1, "en"));
        RecurringJob iocWithOptions = recurring.createOrUpdate("welcome.mail", daily, Mailer.class,
                Mailer::sendDigest, options);
        RecurringJob iocWithPolicy = recurring.createOrUpdate("welcome.all", daily, Mailer.class,
                Mailer::sendDigest, options, MissedRunPolicy.SKIP);

        assertThat(withOptions.definition().queue()).isEqualTo("mail");
        assertThat(withPolicy.definition().missedRunPolicy()).isEqualTo(MissedRunPolicy.SKIP);
        assertThat(ioc.definition().args()).contains(MAILER + "#sendWelcome(long,java.lang.String)");
        assertThat(iocWithOptions.definition().maxRetries()).isEqualTo(1);
        assertThat(iocWithPolicy.definition().missedRunPolicy()).isEqualTo(MissedRunPolicy.SKIP);
    }
}
