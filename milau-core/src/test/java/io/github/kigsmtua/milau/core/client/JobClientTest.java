package io.github.kigsmtua.milau.core.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import io.github.kigsmtua.milau.core.storage.ClaimRequest;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import io.github.kigsmtua.milau.testing.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JobClientTest {

    @JobType("email.send-welcome")
    record SendWelcomeEmail(long userId, String locale) implements JobRequest {}

    record Untyped(int x) implements JobRequest {}

    /**
     * A whole second a minute ahead of every id this JVM has made, so that ids made at {@code NOW}
     * carry {@code NOW}: ids are strictly increasing per JVM.
     */
    private static final Instant NOW = JobId.newId().timestamp().plusSeconds(60).truncatedTo(ChronoUnit.SECONDS);

    private final MutableClock clock = new MutableClock(NOW);
    private final InMemoryJobStorage storage = new InMemoryJobStorage(clock);
    private final JsonMapper jsonMapper = new JacksonJsonMapper();
    private final JobClient client = new JobClient(storage, jsonMapper, clock);

    @Test
    void enqueueStoresAnEnqueuedJobWithTheDefaults() {
        JobId id = client.enqueue(new SendWelcomeEmail(42, "en"));

        Job job = storage.find(id).orElseThrow();
        assertThat(job.state()).isEqualTo(JobState.ENQUEUED);
        assertThat(job.type()).isEqualTo("email.send-welcome");
        assertThat(job.name()).isEqualTo("email.send-welcome");
        assertThat(job.queue()).isEqualTo("default");
        assertThat(job.args()).isEqualTo("{\"userId\":42,\"locale\":\"en\"}");
        assertThat(job.labels()).isEmpty();
        assertThat(job.metadata()).isEmpty();
        assertThat(job.maxRetries()).isEqualTo(10);
        assertThat(job.attempt()).isZero();
        assertThat(job.createdAt()).isEqualTo(NOW);
        assertThat(id.timestamp()).isEqualTo(NOW);
        assertThat(job.version()).isEqualTo(1);
    }

    @Test
    void enqueueAppliesTheOptions() {
        JobOptions options = JobOptions.defaults()
                .withQueue("emails")
                .withName("Welcome user 42")
                .withLabels("onboarding", "tenant:acme")
                .withMetadata("traceparent", "00-abc-def-01")
                .withMaxRetries(3);

        Job job = storage.find(client.enqueue(new SendWelcomeEmail(42, "en"), options)).orElseThrow();

        assertThat(job.queue()).isEqualTo("emails");
        assertThat(job.name()).isEqualTo("Welcome user 42");
        assertThat(job.labels()).containsExactly("onboarding", "tenant:acme");
        assertThat(job.metadata()).containsExactly(Map.entry("traceparent", "00-abc-def-01"));
        assertThat(job.maxRetries()).isEqualTo(3);
    }

    @Test
    void filtersChangeTheOptionsOfEveryJobInTheOrderTheyWereAdded() {
        JobClient filtered = client
                .withFilter((type, options) -> options.withMetadata("type", type).withMetadata("last", "first filter"))
                .withFilter((type, options) -> options.withMetadata("last", "second filter"));

        List<JobId> ids = new ArrayList<>(filtered.enqueueAll(
                List.of(new SendWelcomeEmail(1, "en"), new SendWelcomeEmail(2, "en"))));
        ids.add(filtered.schedule(NOW.plusSeconds(60), new SendWelcomeEmail(3, "en")));

        assertThat(ids).hasSize(3).allSatisfy(id -> assertThat(storage.find(id).orElseThrow().metadata())
                .containsExactlyInAnyOrderEntriesOf(Map.of("type", "email.send-welcome", "last", "second filter")));
        JobId lambda = filtered.enqueue(() -> work());
        assertThat(storage.find(lambda).orElseThrow().metadata()).containsEntry("type", "jvm:method");
        assertThat(storage.find(lambda).orElseThrow().name()).isEqualTo("JobClientTest.work");

        JobId unfiltered = client.enqueue(new SendWelcomeEmail(4, "en"));
        assertThat(storage.find(unfiltered).orElseThrow().metadata()).isEmpty();
    }

    public static void work() {
    }

    @Test
    void aFilterThatThrowsStopsTheJobFromBeingCreated() {
        JobClient filtered = client.withFilter((type, options) -> {
            throw new IllegalStateException("no");
        });

        assertThatThrownBy(() -> filtered.enqueue(new SendWelcomeEmail(1, "en"))).hasMessage("no");
        assertThat(storage.findByState(JobState.ENQUEUED, PageRequest.first(1)).total()).isZero();
    }

    @Test
    void scheduleStoresAJobThatBecomesClaimableAtItsTime() {
        Instant at = NOW.plus(Duration.ofHours(1));

        JobId id = client.schedule(at, new SendWelcomeEmail(42, "en"));

        Job job = storage.find(id).orElseThrow();
        assertThat(job.state()).isEqualTo(JobState.SCHEDULED);
        assertThat(job.readyAt()).contains(at);
        var claim = new ClaimRequest("default", "worker-1", 10, Duration.ofSeconds(30));
        assertThat(storage.claim(claim)).isEmpty();
        clock.set(at);
        assertThat(storage.claim(claim)).extracting(Job::id).containsExactly(id);
    }

    @Test
    void scheduleWithOptionsUsesThem() {
        JobId id = client.schedule(NOW, new SendWelcomeEmail(1, "en"), JobOptions.defaults().withQueue("later"));

        assertThat(storage.find(id).orElseThrow().queue()).isEqualTo("later");
    }

    @Test
    void refusesARequestWithoutAJobType() {
        assertThatThrownBy(() -> client.enqueue(new Untyped(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("@JobType");
        assertThat(storage.findByState(JobState.ENQUEUED, PageRequest.first(10))
                .total()).isZero();
    }

    @Test
    void aHandlerRunsTheStoredJob() throws Exception {
        var received = new java.util.ArrayList<String>();
        JobHandlerRegistry registry = JobHandlerRegistry.builder()
                .register(SendWelcomeEmail.class, (request, context) -> received.add(
                        request.userId() + "/" + request.locale() + "/" + context.attempt() + "/" + context.name()))
                .build();
        client.enqueue(new SendWelcomeEmail(42, "sw"), JobOptions.defaults().withName("welcome"));
        Job claimed = storage.claim(new ClaimRequest("default", "worker-1", 1, Duration.ofSeconds(30))).getFirst();

        registry.find(claimed.type()).orElseThrow().run(claimed, jsonMapper);

        assertThat(received).containsExactly("42/sw/1/welcome");
    }

    @Test
    void optionsAreImmutableAndValidated() {
        JobOptions defaults = JobOptions.defaults();
        JobOptions changed = defaults.withQueue("q").withMetadata(Map.of("a", "1")).withMetadata("b", "2");

        assertThat(defaults.queue()).isEqualTo("default");
        assertThat(changed.metadata()).containsExactly(Map.entry("a", "1"), Map.entry("b", "2"));
        assertThat(changed.withLabels(List.of("x", "x")).labels()).containsExactly("x");
        assertThatThrownBy(() -> defaults.withQueue("bad queue")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> defaults.withMaxRetries(-1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> defaults.withName(" ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void enqueueAllStoresEveryJobInOneCallInOrder() {
        List<SendWelcomeEmail> requests = List.of(
                new SendWelcomeEmail(1, "en"), new SendWelcomeEmail(2, "fr"), new SendWelcomeEmail(3, "sw"));

        List<JobId> ids = client.enqueueAll(requests, JobOptions.defaults().withQueue("emails").withLabels("bulk"));

        assertThat(ids).hasSize(3).doesNotHaveDuplicates();
        for (int i = 0; i < ids.size(); i++) {
            Job job = storage.find(ids.get(i)).orElseThrow();
            assertThat(job.state()).isEqualTo(JobState.ENQUEUED);
            assertThat(job.queue()).isEqualTo("emails");
            assertThat(job.labels()).containsExactly("bulk");
            assertThat(job.args()).contains("\"userId\":" + (i + 1));
        }
        assertThat(client.enqueueAll(List.of())).isEmpty();
    }

    @Test
    void enqueueAllStoresNothingWhenARequestIsInvalid() {
        List<JobRequest> requests = List.of(new SendWelcomeEmail(1, "en"), new Untyped(2));

        assertThatThrownBy(() -> client.enqueueAll(requests)).isInstanceOf(IllegalArgumentException.class);

        assertThat(storage.findByState(JobState.ENQUEUED, PageRequest.first(10))
                .items()).isEmpty();
    }
}
