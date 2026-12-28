package io.github.kigsmtua.milau.sample;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kigsmtua.milau.core.client.RecurringJobClient;
import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.lambda.MethodCall;
import io.github.kigsmtua.milau.core.recurring.RecurringJob;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.storage.postgres.PostgresJobStorage;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.RestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "milau.background-job-server.poll-interval=100ms")
@Import(TestcontainersConfiguration.class)
class SampleApplicationTest {

    private static final ParameterizedTypeReference<Map<String, Object>> JSON = new ParameterizedTypeReference<>() {
    };

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JobStorage storage;

    @Autowired
    RecurringJobClient recurringJobs;

    private RestClient http() {
        return RestClient.create("http://localhost:" + port);
    }

    @Test
    void keepsJobsInTheApplicationsPostgres() {
        assertThat(storage).isInstanceOf(PostgresJobStorage.class);
        assertThat(((PostgresJobStorage) storage).schema()).isEqualTo("milau");
    }

    @Test
    void aSignUpEnqueuesALambdaJobThatSendsTheWelcomeEmail() {
        Map<String, Object> signedUp = http().post().uri("/signups")
                .body(Map.of("email", "ada@example.com"))
                .retrieve()
                .body(JSON);
        long userId = ((Number) signedUp.get("userId")).longValue();
        JobId welcomeJob = JobId.parse((String) signedUp.get("welcomeJobId"));

        String sentTo = await(() -> jdbc.sql("SELECT email FROM welcome_emails WHERE user_id = :id")
                .param("id", userId)
                .query(String.class)
                .optional());
        assertThat(sentTo).isEqualTo("ada@example.com");

        Job job = await(() -> storage.find(welcomeJob).filter(j -> j.state() == JobState.SUCCEEDED));
        assertThat(job.type()).isEqualTo(MethodCall.JOB_TYPE);
        assertThat(job.name()).isEqualTo("WelcomeMailer.sendWelcome");
    }

    @Test
    void theRecurringReportIsRegisteredAndRuns() {
        RecurringJob report = recurringJobs.find("signups.daily-report").orElseThrow();
        assertThat(report.definition().schedule()).isEqualTo(Schedule.cron("55 23 * * *"));

        jdbc.sql("INSERT INTO users (email) VALUES ('grace@example.com')").update();
        recurringJobs.trigger("signups.daily-report");

        long signups = await(() -> jdbc.sql("SELECT signups FROM signup_reports WHERE day = :day")
                .param("day", LocalDate.now(ZoneOffset.UTC))
                .query(Long.class)
                .optional()
                .filter(count -> count > 0));
        assertThat(signups).isPositive();
    }

    @Test
    void healthAndMetricsShowMilau() {
        Map<String, Object> health = http().get().uri("/actuator/health").retrieve().body(JSON);
        assertThat(health).containsEntry("status", "UP");
        @SuppressWarnings("unchecked")
        Map<String, Object> milau = (Map<String, Object>) ((Map<String, Object>) health.get("components")).get("milau");
        assertThat(milau).containsEntry("status", "UP");
        @SuppressWarnings("unchecked")
        Map<String, Object> details = (Map<String, Object>) milau.get("details");
        assertThat(details).containsEntry("storage", "PostgresJobStorage").containsKeys("server", "servers");

        Map<String, Object> jobs = await(() -> Optional.ofNullable(
                http().get().uri("/actuator/metrics/milau.jobs").retrieve().body(JSON)));
        assertThat(jobs).containsEntry("name", "milau.jobs");
        Map<String, Object> servers = http().get().uri("/actuator/metrics/milau.servers").retrieve().body(JSON);
        assertThat(servers).containsEntry("name", "milau.servers");
        Map<String, Object> claims = http().get().uri("/actuator/metrics/milau.storage.operations?tag=operation:claim")
                .retrieve().body(JSON);
        assertThat(claims).containsEntry("name", "milau.storage.operations");
    }

    private static <T> T await(Supplier<Optional<T>> probe) {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (true) {
            Optional<T> value = probe.get();
            if (value.isPresent()) {
                return value.get();
            }
            if (System.nanoTime() > deadline) {
                throw new AssertionError("nothing within 30 seconds");
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }
}
