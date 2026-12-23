package io.github.kigsmtua.milau.dashboard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobFailure;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobLogLevel;
import io.github.kigsmtua.milau.core.job.JobLogLine;
import io.github.kigsmtua.milau.core.job.JobProgress;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.recurring.MissedRunPolicy;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import io.github.kigsmtua.milau.core.storage.ClaimRequest;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.core.storage.ServerInfo;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import io.github.kigsmtua.milau.testing.TestJobs;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class MilauDashboardTest {

    private final InMemoryJobStorage storage = new InMemoryJobStorage();
    private final JacksonJsonMapper json = new JacksonJsonMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private MilauDashboard dashboard;

    @AfterEach
    void close() {
        if (dashboard != null) {
            dashboard.close();
        }
        http.close();
    }

    // ------------------------------------------------------------------ the UI

    @Test
    void servesTheSinglePageUiAndItsAssets() throws Exception {
        start(MilauDashboard.builder(storage));

        HttpResponse<String> index = get("");
        assertThat(index.statusCode()).isEqualTo(200);
        assertThat(index.headers().firstValue("Content-Type")).hasValue("text/html; charset=utf-8");
        assertThat(index.headers().firstValue("Cache-Control")).hasValue("no-cache");
        assertThat(index.headers().firstValue("Content-Security-Policy")).hasValueSatisfying(
                csp -> assertThat(csp).contains("default-src 'self'", "frame-ancestors 'none'"));
        assertThat(index.body()).contains("<div id=\"root\"></div>");

        Matcher script = Pattern.compile("src=\"\\./(assets/[^\"]+\\.js)\"").matcher(index.body());
        assertThat(script.find()).as("index.html loads a hashed script").isTrue();
        HttpResponse<String> asset = get(script.group(1));
        assertThat(asset.statusCode()).isEqualTo(200);
        assertThat(asset.headers().firstValue("Content-Type")).hasValue("text/javascript; charset=utf-8");
        assertThat(asset.headers().firstValue("Cache-Control")).hasValue("public, max-age=31536000, immutable");
        assertThat(asset.body()).isNotEmpty();

        String etag = asset.headers().firstValue("ETag").orElseThrow();
        HttpResponse<String> revalidated = send(request(script.group(1)).header("If-None-Match", etag).GET());
        assertThat(revalidated.statusCode()).isEqualTo(304);
    }

    @Test
    void compressesTextAssetsForClientsThatAcceptGzip() throws Exception {
        start(MilauDashboard.builder(storage));
        Matcher script = Pattern.compile("src=\"\\./(assets/[^\"]+\\.js)\"").matcher(get("").body());
        assertThat(script.find()).isTrue();

        HttpResponse<byte[]> gzipped = http.send(request(script.group(1)).header("Accept-Encoding", "gzip").GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());

        assertThat(gzipped.headers().firstValue("Content-Encoding")).hasValue("gzip");
        assertThat(gzipped.headers().firstValue("Vary")).hasValue("Accept-Encoding");
        assertThat(gzipped.body()).startsWith(0x1f, 0x8b);
    }

    @Test
    void servesNothingOutsideTheUiFolder() throws Exception {
        start(MilauDashboard.builder(storage));

        for (String path : List.of("missing.js", "%2e%2e/MilauDashboard.class", "assets/..%2findex.html",
                "..%5cindex.html", "io/github/kigsmtua/milau/dashboard/MilauDashboard.class")) {
            assertThat(get(path).statusCode()).as(path).isEqualTo(404);
        }
        assertThat(send(request("").POST(HttpRequest.BodyPublishers.noBody())).statusCode()).isEqualTo(405);
    }

    // ------------------------------------------------------------------ the REST API

    @Test
    void answersTheOverviewAsJson() throws Exception {
        storage.create(TestJobs.enqueued("default", Clock.systemUTC()));
        start(MilauDashboard.builder(storage));

        HttpResponse<String> response = get("api/v1/overview");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).hasValue("application/json; charset=utf-8");
        assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
        Map<String, Object> overview = json(response);
        assertThat(map(overview.get("jobs"))).containsEntry("ENQUEUED", 1).containsEntry("FAILED", 0);
        assertThat(overview.get("servers")).isEqualTo(0);
        assertThat(overview.get("recurringJobs")).isEqualTo(0);
    }

    @Test
    void listsJobsByStateWithPaging() throws Exception {
        for (int i = 0; i < 3; i++) {
            storage.create(TestJobs.enqueued("default", Clock.systemUTC()));
        }
        start(MilauDashboard.builder(storage));

        Map<String, Object> page = json(get("api/v1/jobs?state=enqueued&offset=1&limit=1&order=oldest"));

        assertThat(page.get("total")).isEqualTo(3);
        assertThat(page.get("offset")).isEqualTo(1);
        assertThat(page.get("order")).isEqualTo("oldest");
        assertThat((List<?>) page.get("items")).hasSize(1);
        assertThat(get("api/v1/jobs").statusCode()).isEqualTo(400);
        assertThat(json(get("api/v1/jobs?state=nope")).get("error")).asString().contains("state must be one of");
        assertThat(get("api/v1/jobs?state=FAILED&limit=x").statusCode()).isEqualTo(400);
        assertThat(get("api/v1/jobs?state=FAILED&limit=5000").statusCode()).isEqualTo(400);
    }

    @Test
    void showsAJobAndRequeuesAndDeletesIt() throws Exception {
        Job failed = failedJob();
        start(MilauDashboard.builder(storage));
        String path = "api/v1/jobs/" + failed.id();

        Map<String, Object> detail = json(get(path));
        assertThat(map(detail.get("job")).get("state")).isEqualTo("FAILED");
        assertThat((List<?>) detail.get("history")).hasSize(3);

        HttpResponse<String> withoutHeader = send(request(path + "/requeue").POST(HttpRequest.BodyPublishers.noBody()));
        assertThat(withoutHeader.statusCode()).isEqualTo(403);
        assertThat(storage.find(failed.id()).orElseThrow().state()).isEqualTo(JobState.FAILED);

        HttpResponse<String> requeued = post(path + "/requeue", "");
        assertThat(requeued.statusCode()).isEqualTo(200);
        assertThat(map(json(requeued).get("job")).get("state")).isEqualTo("ENQUEUED");

        HttpResponse<String> deleted = send(request(path).header(DashboardHandler.CSRF_HEADER, "1").DELETE());
        assertThat(deleted.statusCode()).isEqualTo(200);
        assertThat(storage.find(failed.id()).orElseThrow().state()).isEqualTo(JobState.DELETED);

        HttpResponse<String> again = send(request(path).header(DashboardHandler.CSRF_HEADER, "1").DELETE());
        assertThat(again.statusCode()).isEqualTo(409);
        assertThat(json(again)).containsEntry("status", 409).containsKey("error");
    }

    @Test
    void appliesBulkActionsToManyJobs() throws Exception {
        Job first = failedJob();
        Job second = failedJob();
        start(MilauDashboard.builder(storage));

        HttpResponse<String> response = post("api/v1/jobs/delete",
                "{\"ids\":[\"" + first.id() + "\",\"" + second.id() + "\",\"junk\"]}");

        assertThat(response.statusCode()).isEqualTo(200);
        Map<String, Object> result = json(response);
        assertThat(result.get("changed")).isEqualTo(2);
        assertThat(result.get("refused")).isEqualTo(1);
        assertThat(post("api/v1/jobs/requeue", "{\"ids\": 5}").statusCode()).isEqualTo(400);
        assertThat(post("api/v1/jobs/requeue", "not json").statusCode()).isEqualTo(400);
    }

    @Test
    void triggersAndDeletesRecurringJobs() throws Exception {
        storage.saveRecurringJob(new RecurringJobDefinition("reports.daily", Schedule.cron("@daily"), "reports.build",
                "default", "Daily report", "{}", List.of(), Map.of(), 3, MissedRunPolicy.RUN_ONCE));
        start(MilauDashboard.builder(storage));

        Map<String, Object> page = json(get("api/v1/recurring-jobs"));
        assertThat(page.get("total")).isEqualTo(1);
        assertThat(json(get("api/v1/recurring-jobs/reports.daily")).get("schedule")).isEqualTo("@daily");

        HttpResponse<String> triggered = post("api/v1/recurring-jobs/reports.daily/trigger", "");
        assertThat(triggered.statusCode()).isEqualTo(200);
        assertThat(json(triggered).get("recurringJobId")).isEqualTo("reports.daily");
        assertThat(storage.findByState(JobState.ENQUEUED, PageRequest.first(10)).total())
                .isEqualTo(1);

        HttpResponse<String> deleted = send(request("api/v1/recurring-jobs/reports.daily")
                .header(DashboardHandler.CSRF_HEADER, "1").DELETE());
        assertThat(deleted.statusCode()).isEqualTo(204);
        assertThat(storage.findRecurringJob("reports.daily")).isEmpty();
        assertThat(get("api/v1/recurring-jobs/reports.daily").statusCode()).isEqualTo(404);
    }

    @Test
    void listsServers() throws Exception {
        storage.heartbeat(new ServerInfo("server-1", "host-1", List.of("default"), 4));
        start(MilauDashboard.builder(storage));

        HttpResponse<String> response = get("api/v1/servers");

        assertThat(response.statusCode()).isEqualTo(200);
        List<?> servers = json.fromJson(response.body(), List.class);
        assertThat(servers).hasSize(1);
        assertThat(map(servers.getFirst())).containsEntry("id", "server-1").containsEntry("workerCount", 4);
    }

    @Test
    void answersUnknownRoutesAndMethodsWithJsonErrors() throws Exception {
        start(MilauDashboard.builder(storage));

        HttpResponse<String> unknown = get("api/v1/nothing");
        assertThat(unknown.statusCode()).isEqualTo(404);
        assertThat(json(unknown)).containsEntry("status", 404);
        assertThat(get("api/v2/overview").statusCode()).isEqualTo(404);

        HttpResponse<String> wrongMethod = send(request("api/v1/overview").header(DashboardHandler.CSRF_HEADER, "1")
                .PUT(HttpRequest.BodyPublishers.noBody()));
        assertThat(wrongMethod.statusCode()).isEqualTo(405);
        assertThat(wrongMethod.headers().firstValue("Allow")).hasValue("GET");
        assertThat(get("api/v1/jobs/not-a-job").statusCode()).isEqualTo(400);
    }

    // ------------------------------------------------------------------ security

    @Test
    void basicAuthenticationGuardsTheUiAndTheApi() throws Exception {
        Job failed = failedJob();
        start(MilauDashboard.builder(storage).basicAuth("admin", "s3cret"));

        assertThat(get("").statusCode()).isEqualTo(401);
        assertThat(get("").headers().firstValue("WWW-Authenticate")).hasValueSatisfying(
                value -> assertThat(value).startsWith("Basic realm=\"Milau dashboard\""));
        assertThat(send(request("api/v1/overview").header("Authorization", basic("admin", "wrong")).GET()).statusCode())
                .isEqualTo(401);
        assertThat(send(request("api/v1/overview").header("Authorization", basic("someone", "s3cret")).GET()).statusCode())
                .isEqualTo(401);

        HttpResponse<String> info = send(request("api/v1/info").header("Authorization", basic("admin", "s3cret")).GET());
        assertThat(info.statusCode()).isEqualTo(200);
        assertThat(json(info)).containsEntry("user", "admin");

        HttpResponse<String> requeued = send(request("api/v1/jobs/" + failed.id() + "/requeue")
                .header("Authorization", basic("admin", "s3cret"))
                .header(DashboardHandler.CSRF_HEADER, "1")
                .POST(HttpRequest.BodyPublishers.noBody()));
        assertThat(requeued.statusCode()).isEqualTo(200);
        assertThat(storage.find(failed.id()).orElseThrow().current())
                .hasFieldOrPropertyWithValue("reason", "requeued from the dashboard by admin");
    }

    @Test
    void withoutAuthenticationARequestForAForeignHostIsRefused() throws Exception {
        Job failed = failedJob();
        start(MilauDashboard.builder(storage));

        RawResponse refused = rawRequest("GET", "api/v1/jobs/" + failed.id(), "attacker.example:8000", Map.of());
        assertThat(refused.statusCode()).isEqualTo(421);
        assertThat(refused.contentType()).isEqualTo("application/json; charset=utf-8");
        assertThat(map(json.fromJson(refused.body(), Map.class)).get("error").toString()).contains("attacker.example:8000", "allowedHosts");
        assertThat(rawRequest("POST", "api/v1/jobs/" + failed.id() + "/requeue", "attacker.example",
                Map.of(DashboardHandler.CSRF_HEADER, "1")).statusCode()).isEqualTo(421);
        assertThat(rawRequest("GET", "", "127.0.0.1.attacker.example", Map.of()).statusCode()).isEqualTo(421);
        assertThat(rawRequest("GET", "api/v1/overview", null, Map.of()).statusCode()).isBetween(400, 499);
        assertThat(storage.find(failed.id()).orElseThrow().state()).isEqualTo(JobState.FAILED);
    }

    @Test
    void withoutAuthenticationLoopbackAndAllowedHostsAreAnswered() throws Exception {
        start(MilauDashboard.builder(storage).allowedHosts("Milau.Internal", "::2"));

        for (String host : List.of("localhost", "localhost:8000", "LOCALHOST", "127.0.0.1", "127.0.0.1:9",
                "[::1]", "[::1]:8000", "[0:0:0:0:0:0:0:1]:8000", "milau.internal", "milau.internal:443", "[::2]:80",
                "[0::2]")) {
            assertThat(rawRequest("GET", "api/v1/overview", host, Map.of()).statusCode()).as(host).isEqualTo(200);
        }
        assertThat(rawRequest("GET", "api/v1/overview", "other.internal", Map.of()).statusCode()).isEqualTo(421);
        assertThatThrownBy(() -> MilauDashboard.builder(storage).allowedHosts("milau.internal:8080"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MilauDashboard.builder(storage).allowedHosts(" "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void withoutAuthenticationTheDashboardAnswersAtItsOwnUri() throws Exception {
        start(MilauDashboard.builder(storage).host("::1"));

        assertThat(dashboard.uri().getHost()).isEqualTo("[0:0:0:0:0:0:0:1]");
        assertThat(get("api/v1/overview").statusCode()).isEqualTo(200);
        assertThat(rawRequest("GET", "api/v1/overview", "[::1]", Map.of()).statusCode()).isEqualTo(200);
    }

    @Test
    void withBasicAuthenticationAnyHostIsAnswered() throws Exception {
        start(MilauDashboard.builder(storage).basicAuth("admin", "s3cret"));

        assertThat(rawRequest("GET", "api/v1/overview", "attacker.example", Map.of()).statusCode()).isEqualTo(401);
        assertThat(rawRequest("GET", "api/v1/overview", "dashboard.example",
                Map.of("Authorization", basic("admin", "s3cret"))).statusCode()).isEqualTo(200);
    }

    @Test
    void readOnlyModeRefusesChanges() throws Exception {
        Job failed = failedJob();
        start(MilauDashboard.builder(storage).readOnly(true));

        assertThat(json(get("api/v1/info"))).containsEntry("readOnly", true);
        HttpResponse<String> refused = post("api/v1/jobs/" + failed.id() + "/requeue", "");
        assertThat(refused.statusCode()).isEqualTo(403);
        assertThat(json(refused).get("error")).isEqualTo("the dashboard is read-only");
        assertThat(storage.find(failed.id()).orElseThrow().state()).isEqualTo(JobState.FAILED);
    }

    @Test
    void canBeServedUnderAContextPath() throws Exception {
        start(MilauDashboard.builder(storage).contextPath("/ops/milau/"));

        assertThat(dashboard.uri().getPath()).isEqualTo("/ops/milau/");
        assertThat(get("").body()).contains("<div id=\"root\"></div>");
        assertThat(get("api/v1/overview").statusCode()).isEqualTo(200);

        HttpResponse<String> withoutSlash = http.send(HttpRequest.newBuilder(
                dashboard.uri().resolve("/ops/milau")).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(withoutSlash.statusCode()).isEqualTo(308);
        assertThat(withoutSlash.headers().firstValue("Location")).hasValue("/ops/milau/");
        assertThat(http.send(HttpRequest.newBuilder(dashboard.uri().resolve("/ops/milaux/")).GET().build(),
                HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(404);
        assertThatThrownBy(() -> MilauDashboard.builder(storage).contextPath("ops"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ------------------------------------------------------------------ live updates

    @Test
    void streamsTheOverviewAndEveryChangeAsServerSentEvents() throws Exception {
        start(MilauDashboard.builder(storage).liveUpdateInterval(Duration.ofMillis(100)));
        BlockingQueue<String> events = openEventStream();

        Map<String, Object> first = nextOverview(events);
        assertThat(map(first.get("jobs"))).containsEntry("ENQUEUED", 0);

        storage.create(TestJobs.enqueued("default", Clock.systemUTC()));

        Map<String, Object> changed = nextOverview(events);
        while (map(changed.get("jobs")).get("ENQUEUED").equals(0)) {
            changed = nextOverview(events);
        }
        assertThat(map(changed.get("jobs"))).containsEntry("ENQUEUED", 1);
    }

    @Test
    void streamsAFollowedJobsLogProgressAndState() throws Exception {
        start(MilauDashboard.builder(storage).liveUpdateInterval(Duration.ofMillis(100)));
        storage.create(TestJobs.enqueued("follow", Clock.systemUTC()));
        Job job = storage.claim(new ClaimRequest("follow", "worker-1", 1, Duration.ofMinutes(5))).getFirst();
        storage.appendLog(job.id(), List.of(line("seen"), line("missed")));
        BlockingQueue<String> events = openEventStream("?job=" + job.id() + "&after=1", Map.of());

        Map<String, Object> first = nextEvent(events, "job");
        assertThat(first).containsEntry("id", job.id().toString()).containsEntry("state", "PROCESSING")
                .containsEntry("progress", null);
        assertThat(messages(first)).containsExactly("missed");

        storage.saveProgress(job.id(), new JobProgress(1, 1, 4, Instant.now()));
        Map<String, Object> progressed = nextEvent(events, "job");
        assertThat(map(progressed.get("progress"))).containsEntry("percent", 25).containsEntry("total", 4);
        assertThat(messages(progressed)).isEmpty();

        storage.appendLog(job.id(), List.of(line("three\nlines\nlong")));
        assertThat(messages(nextEvent(events, "job"))).containsExactly("three\nlines\nlong");

        storage.complete(job);
        assertThat(nextEvent(events, "job")).containsEntry("state", "SUCCEEDED");

        // A browser that reconnects by itself says which line it got last.
        BlockingQueue<String> again = openEventStream("?job=" + job.id() + "&after=1", Map.of("Last-Event-ID", "2"));
        assertThat(messages(nextEvent(again, "job"))).containsExactly("three\nlines\nlong");
        assertThat(get("api/v1/events?job=nope").statusCode()).isEqualTo(400);
        assertThat(get("api/v1/events?job=" + job.id() + "&after=x").statusCode()).isEqualTo(400);
    }

    @Test
    void servesAJobsLogAndProgress() throws Exception {
        start(MilauDashboard.builder(storage));
        storage.create(TestJobs.enqueued("follow", Clock.systemUTC()));
        Job job = storage.claim(new ClaimRequest("follow", "worker-1", 1, Duration.ofMinutes(5))).getFirst();
        storage.appendLog(job.id(), List.of(line("one"), line("two")));
        storage.saveProgress(job.id(), new JobProgress(1, 1, 2, Instant.now()));

        assertThat(map(json(get("api/v1/jobs/" + job.id())).get("progress"))).containsEntry("percent", 50);
        assertThat(messages(json(get("api/v1/jobs/" + job.id() + "/log")))).containsExactly("one", "two");
        assertThat(messages(json(get("api/v1/jobs/" + job.id() + "/log?after=1&limit=5")))).containsExactly("two");
        assertThat(get("api/v1/jobs/" + job.id() + "/log?after=x").statusCode()).isEqualTo(400);
        assertThat(get("api/v1/jobs/" + job.id() + "/log?limit=4294967297").statusCode()).isEqualTo(400);
        assertThat(get("api/v1/jobs/" + JobId.newId() + "/log").statusCode()).isEqualTo(404);
    }

    private static JobLogLine line(String message) {
        return JobLogLine.of(1, Instant.now(), JobLogLevel.INFO, message);
    }

    /** The messages of a log's or an update's lines. */
    private static List<Object> messages(Map<String, Object> log) {
        return ((List<?>) log.get("lines")).stream().map(item -> map(item).get("message")).toList();
    }

    @Test
    void closingTheDashboardEndsOpenStreamsAndFreesThePort() throws Exception {
        start(MilauDashboard.builder(storage).port(0));
        int port = dashboard.port();
        BlockingQueue<String> events = openEventStream();
        nextOverview(events);

        dashboard.close();

        String line = events.poll(10, TimeUnit.SECONDS);
        while (line != null && !line.equals(END_OF_STREAM)) {
            line = events.poll(10, TimeUnit.SECONDS);
        }
        assertThat(line).as("the stream ends").isEqualTo(END_OF_STREAM);
        try (MilauDashboard again = MilauDashboard.builder(storage).port(port).build().start()) {
            assertThat(again.port()).isEqualTo(port);
        }
        assertThatThrownBy(dashboard::port).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void startsOnce() {
        start(MilauDashboard.builder(storage));

        assertThatThrownBy(dashboard::start).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> MilauDashboard.builder(storage).port(dashboard.port()).build().start())
                .isInstanceOf(UncheckedIOException.class);
    }

    // ------------------------------------------------------------------ helpers

    private static final String END_OF_STREAM = "<end of stream>";

    private void start(MilauDashboard.Builder builder) {
        dashboard = builder.port(0).build().start();
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(dashboard.uri().resolve(path)).timeout(Duration.ofSeconds(10));
    }

    private HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return send(request(path).GET());
    }

    private HttpResponse<String> post(String path, String body) throws IOException, InterruptedException {
        return send(request(path)
                .header(DashboardHandler.CSRF_HEADER, "1")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws IOException, InterruptedException {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /**
     * Sends a request over a plain socket, since the JDK's HTTP client does not let a request name
     * its own {@code Host}; a {@code null} host sends none.
     */
    private RawResponse rawRequest(String method, String path, String host, Map<String, String> headers)
            throws IOException {
        URI uri = dashboard.uri().resolve(path);
        try (var socket = new Socket(uri.getHost(), uri.getPort())) {
            socket.setSoTimeout(10_000);
            var request = new StringBuilder(method + " " + uri.getRawPath() + " HTTP/1.1\r\n");
            if (host != null) {
                request.append("Host: ").append(host).append("\r\n");
            }
            headers.forEach((name, value) -> request.append(name).append(": ").append(value).append("\r\n"));
            request.append("Content-Length: 0\r\nConnection: close\r\n\r\n");
            OutputStream out = socket.getOutputStream();
            out.write(request.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
            var in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            int status = Integer.parseInt(in.readLine().split(" ")[1]);
            String contentType = null;
            for (String line = in.readLine(); line != null && !line.isEmpty(); line = in.readLine()) {
                if (line.toLowerCase(java.util.Locale.ROOT).startsWith("content-type:")) {
                    contentType = line.substring(line.indexOf(':') + 1).strip();
                }
            }
            var body = new StringBuilder();
            for (int c = in.read(); c >= 0; c = in.read()) {
                body.append((char) c);
            }
            return new RawResponse(status, contentType, body.toString());
        }
    }

    private record RawResponse(int statusCode, String contentType, String body) {
    }

    private Map<String, Object> json(HttpResponse<String> response) {
        return map(json.fromJson(response.body(), Map.class));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    private static String basic(String username, String password) {
        return "Basic " + Base64.getEncoder().encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    private Job failedJob() {
        storage.create(TestJobs.enqueued("fail", Clock.systemUTC()));
        Job claimed = storage.claim(new ClaimRequest("fail", "worker-1", 1, Duration.ofMinutes(5))).getFirst();
        return storage.fail(claimed, JobFailure.of(new IllegalStateException("boom")));
    }

    /** Reads the event stream's lines on a virtual thread; the stream's end is {@link #END_OF_STREAM}. */
    private BlockingQueue<String> openEventStream() throws IOException, InterruptedException {
        return openEventStream("", Map.of());
    }

    private BlockingQueue<String> openEventStream(String query, Map<String, String> headers)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(dashboard.uri().resolve("api/v1/events" + query)).GET();
        headers.forEach(request::header);
        HttpResponse<Stream<String>> response = http.send(request.build(), HttpResponse.BodyHandlers.ofLines());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).hasValue("text/event-stream; charset=utf-8");
        var lines = new LinkedBlockingQueue<String>();
        Thread.ofVirtual().start(() -> {
            try (Stream<String> body = response.body()) {
                body.forEach(lines::add);
            } catch (UncheckedIOException e) {
                // The stream broke off.
            }
            lines.add(END_OF_STREAM);
        });
        return lines;
    }

    private Map<String, Object> nextOverview(BlockingQueue<String> lines) throws InterruptedException {
        return nextEvent(lines, "overview");
    }

    private Map<String, Object> nextEvent(BlockingQueue<String> lines, String name) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        boolean wanted = false;
        while (System.nanoTime() < deadline) {
            String line = lines.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            assertThat(line).as("an " + name + " event within 10 seconds").isNotNull().isNotEqualTo(END_OF_STREAM);
            if (line.startsWith("event: ")) {
                wanted = line.equals("event: " + name);
            } else if (wanted && line.startsWith("data: ")) {
                return map(json.fromJson(line.substring("data: ".length()), Map.class));
            }
        }
        throw new AssertionError("no " + name + " event within 10 seconds");
    }
}
