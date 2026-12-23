package io.github.kigsmtua.milau.dashboard;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import io.github.kigsmtua.milau.core.json.JsonMapperException;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.dashboard.api.DashboardApi;
import io.github.kigsmtua.milau.dashboard.api.DashboardApiException;
import io.github.kigsmtua.milau.dashboard.api.JobUpdate;
import io.github.kigsmtua.milau.dashboard.api.Overview;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Answers every request under the dashboard's context path: the REST API under {@code api/v1/}, the
 * live-update event stream at {@code api/v1/events}, and the UI's files everywhere else.
 *
 * <p>Each request runs on its own virtual thread, so an open event stream costs a parked virtual
 * thread and no platform thread.
 */
final class DashboardHandler implements HttpHandler {

    private static final Logger LOG = LoggerFactory.getLogger(DashboardHandler.class);

    static final String API_PREFIX = "api/" + DashboardApi.API_VERSION + "/";

    /**
     * The header a request that changes something must carry. A browser sends a custom header
     * across origins only after a CORS preflight, which the dashboard never grants, so another site
     * cannot make a signed-in user's browser change jobs.
     */
    static final String CSRF_HEADER = "X-Milau-Dashboard";

    /** How long an idle event stream waits before it sends a comment, so proxies keep it open. */
    static final Duration KEEP_ALIVE = Duration.ofSeconds(15);

    /** The largest request body read, enough for {@value DashboardApi#MAX_BULK_IDS} job ids. */
    private static final int MAX_BODY_BYTES = 256 * 1024;

    private static final String CONTENT_SECURITY_POLICY = "default-src 'self'; img-src 'self' data:; "
            + "style-src 'self'; script-src 'self'; connect-src 'self'; base-uri 'none'; form-action 'none'; "
            + "frame-ancestors 'none'";

    private final DashboardApi api;
    private final JsonMapper jsonMapper;
    private final StaticAssets assets;
    private final LiveUpdates liveUpdates;
    private final String contextPath;
    private final Set<String> allowedHosts;
    private final List<Route> routes;

    /**
     * @param allowedHosts the host names a request's {@code Host} header may name, lowercase and
     *     without a port; {@code null} to accept any, when basic authentication guards the dashboard
     */
    DashboardHandler(DashboardApi api, JsonMapper jsonMapper, StaticAssets assets, LiveUpdates liveUpdates,
            String contextPath, Set<String> allowedHosts) {
        this.api = api;
        this.jsonMapper = jsonMapper;
        this.assets = assets;
        this.liveUpdates = liveUpdates;
        this.contextPath = contextPath;
        this.allowedHosts = allowedHosts == null ? null : Set.copyOf(allowedHosts);
        this.routes = routes();
    }

    /**
     * Returns the host part of a {@code Host} header or an allowed host: lowercase, without a port,
     * with an IPv6 address in its canonical form and in brackets, so equal addresses compare equal.
     */
    static String hostName(String hostAndPort) {
        String host = hostAndPort.strip().toLowerCase(Locale.ROOT);
        String ipv6;
        if (host.startsWith("[")) {
            int close = host.indexOf(']');
            ipv6 = close < 0 ? host.substring(1) : host.substring(1, close);
        } else {
            int colon = host.indexOf(':');
            if (colon < 0 || host.indexOf(':', colon + 1) < 0) {
                return colon < 0 ? host : host.substring(0, colon);
            }
            ipv6 = host;
        }
        try {
            return "[" + InetAddress.ofLiteral(ipv6).getHostAddress() + "]";
        } catch (IllegalArgumentException e) {
            return "[" + ipv6 + "]";
        }
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getResponseHeaders();
            headers.set("X-Content-Type-Options", "nosniff");
            headers.set("X-Frame-Options", "DENY");
            headers.set("Referrer-Policy", "no-referrer");
            headers.set("Content-Security-Policy", CONTENT_SECURITY_POLICY);

            if (allowedHosts != null) {
                String host = exchange.getRequestHeaders().getFirst("Host");
                if (host == null || !allowedHosts.contains(hostName(host))) {
                    sendError(exchange, 421, "this dashboard does not answer for host '"
                            + Objects.requireNonNullElse(host, "") + "'; add it with allowedHosts or turn on basic"
                            + " authentication");
                    return;
                }
            }

            String rawPath = exchange.getRequestURI().getRawPath();
            if (!rawPath.startsWith(contextPath)) {
                if (rawPath.equals(contextPath.substring(0, contextPath.length() - 1))) {
                    // The UI's URLs are relative to the context path, which must end in a slash.
                    headers.set("Location", contextPath);
                    exchange.sendResponseHeaders(308, -1);
                } else {
                    sendError(exchange, 404, "not found");
                }
                return;
            }
            dispatch(exchange, rawPath.substring(contextPath.length()));
        } catch (IOException e) {
            // The client went away.
            LOG.debug("Milau dashboard could not answer {}", exchange.getRequestURI(), e);
        }
    }

    private void dispatch(HttpExchange exchange, String path) throws IOException {
        try {
            if (path.equals(API_PREFIX + "events")) {
                if (requireMethod(exchange, "GET")) {
                    streamEvents(exchange);
                }
            } else if (path.startsWith(API_PREFIX)) {
                answerApi(exchange, path.substring(API_PREFIX.length()));
            } else if (path.equals("api") || path.startsWith("api/")) {
                sendError(exchange, 404, "no such API; this dashboard serves " + contextPath + API_PREFIX);
            } else {
                if (requireMethod(exchange, "GET", "HEAD") && !assets.serve(exchange, path)) {
                    sendError(exchange, 404, assets.present() ? "not found" : "the dashboard UI is not in this build");
                }
            }
        } catch (DashboardApiException e) {
            sendError(exchange, e.reason().httpStatus(), e.getMessage());
        } catch (RuntimeException e) {
            LOG.error("Milau dashboard failed to answer {} {}", exchange.getRequestMethod(), exchange.getRequestURI(), e);
            if (exchange.getResponseCode() == -1) {
                sendError(exchange, 500, "the dashboard failed to answer; see the server log");
            }
        }
    }

    // ------------------------------------------------------------------ REST API

    /** One API route: a method and a path template whose {@code {name}} segments match any segment. */
    private record Route(String method, List<String> template, Action action) {

        Map<String, String> match(List<String> segments) {
            if (segments.size() != template.size()) {
                return null;
            }
            var params = new LinkedHashMap<String, String>();
            for (int i = 0; i < segments.size(); i++) {
                String part = template.get(i);
                if (part.startsWith("{")) {
                    params.put(part.substring(1, part.length() - 1), segments.get(i));
                } else if (!part.equals(segments.get(i))) {
                    return null;
                }
            }
            return params;
        }
    }

    @FunctionalInterface
    private interface Action {
        Object run(Request request) throws IOException;
    }

    /** What a route sees of a request. */
    private record Request(HttpExchange exchange, Map<String, String> path, Map<String, String> query) {

        String user() {
            return exchange.getPrincipal() == null ? null : exchange.getPrincipal().getUsername();
        }

        String param(String name) {
            return path.get(name);
        }

        int intQuery(String name, int defaultValue) {
            long value = longQuery(name, defaultValue);
            if (value != (int) value) {
                throw badRequest(name + " is out of range: " + value);
            }
            return (int) value;
        }

        long longQuery(String name, long defaultValue) {
            String value = query.get(name);
            if (value == null || value.isEmpty()) {
                return defaultValue;
            }
            try {
                return Long.parseLong(value);
            } catch (NumberFormatException e) {
                throw badRequest(name + " must be a whole number, got '" + value + "'");
            }
        }

        <E extends Enum<E>> E enumQuery(String name, Class<E> type, E defaultValue) {
            String value = query.get(name);
            if (value == null || value.isEmpty()) {
                if (defaultValue == null) {
                    throw badRequest(name + " is required: one of " + names(type));
                }
                return defaultValue;
            }
            try {
                return Enum.valueOf(type, value.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw badRequest(name + " must be one of " + names(type) + ", got '" + value + "'");
            }
        }

        private static String names(Class<? extends Enum<?>> type) {
            return Arrays.stream(type.getEnumConstants())
                    .map(constant -> constant.name().toLowerCase(Locale.ROOT))
                    .collect(Collectors.joining(", "));
        }
    }

    /** What a route answers when it has nothing to say: HTTP 204. */
    private static final Object NO_CONTENT = new Object();

    private List<Route> routes() {
        return List.of(
                route("GET", "info", request -> api.info(request.user())),
                route("GET", "overview", _ -> api.overview()),
                route("GET", "jobs", request -> api.jobs(
                        request.enumQuery("state", JobState.class, null),
                        request.intQuery("offset", 0),
                        request.intQuery("limit", DashboardApi.DEFAULT_PAGE_SIZE),
                        request.enumQuery("order", DashboardApi.Order.class, DashboardApi.Order.NEWEST))),
                route("POST", "jobs/requeue", request -> api.requeueAll(readIds(request.exchange()), request.user())),
                route("POST", "jobs/delete", request -> api.deleteAll(readIds(request.exchange()), request.user())),
                route("GET", "jobs/{id}", request -> api.job(request.param("id"))),
                route("GET", "jobs/{id}/log", request -> api.log(
                        request.param("id"),
                        request.longQuery("after", 0),
                        request.intQuery("limit", PageRequest.MAX_LIMIT))),
                route("DELETE", "jobs/{id}", request -> api.delete(request.param("id"), request.user())),
                route("POST", "jobs/{id}/requeue", request -> api.requeue(request.param("id"), request.user())),
                route("GET", "recurring-jobs", request -> api.recurringJobs(
                        request.intQuery("offset", 0),
                        request.intQuery("limit", DashboardApi.DEFAULT_PAGE_SIZE))),
                route("GET", "recurring-jobs/{id}", request -> api.recurringJob(request.param("id"))),
                route("DELETE", "recurring-jobs/{id}", request -> {
                    api.deleteRecurringJob(request.param("id"));
                    return NO_CONTENT;
                }),
                route("POST", "recurring-jobs/{id}/trigger", request -> api.trigger(request.param("id"))),
                route("GET", "servers", _ -> api.servers()));
    }

    private static Route route(String method, String template, Action action) {
        return new Route(method, List.of(template.split("/")), action);
    }

    private void answerApi(HttpExchange exchange, String rawPath) throws IOException {
        String method = exchange.getRequestMethod();
        // A plus sign is itself in a path, not a space as in a query.
        List<String> segments = Arrays.stream(rawPath.split("/", -1))
                .map(segment -> decode(segment.replace("+", "%2B")))
                .toList();
        var allowed = new LinkedHashSet<String>();
        for (Route route : routes) {
            Map<String, String> params = route.match(segments);
            if (params == null) {
                continue;
            }
            if (!route.method().equals(method)) {
                allowed.add(route.method());
                continue;
            }
            if (!method.equals("GET") && exchange.getRequestHeaders().getFirst(CSRF_HEADER) == null) {
                sendError(exchange, 403, "a " + method + " request needs the " + CSRF_HEADER + " header");
                return;
            }
            answer(exchange, route, new Request(exchange, params, query(exchange)));
            return;
        }
        if (allowed.isEmpty()) {
            sendError(exchange, 404, "no such API: " + method + " " + contextPath + API_PREFIX + rawPath);
        } else {
            exchange.getResponseHeaders().set("Allow", String.join(", ", allowed));
            sendError(exchange, 405, method + " is not allowed here; use " + String.join(" or ", allowed));
        }
    }

    private void answer(HttpExchange exchange, Route route, Request request) throws IOException {
        Object result = route.action().run(request);
        if (result == NO_CONTENT) {
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(204, -1);
        } else {
            sendJson(exchange, 200, result);
        }
    }

    private List<String> readIds(HttpExchange exchange) throws IOException {
        byte[] body;
        try (InputStream in = exchange.getRequestBody()) {
            body = in.readNBytes(MAX_BODY_BYTES + 1);
        }
        if (body.length > MAX_BODY_BYTES) {
            throw badRequest("the request body is larger than " + MAX_BODY_BYTES + " bytes");
        }
        Object json;
        try {
            json = jsonMapper.fromJson(new String(body, StandardCharsets.UTF_8), Object.class);
        } catch (JsonMapperException e) {
            throw badRequest("the request body must be JSON such as {\"ids\": [\"...\"]}");
        }
        if (!(json instanceof Map<?, ?> object) || !(object.get("ids") instanceof List<?> items)) {
            throw badRequest("the request body must be a JSON object with an array of job ids, \"ids\"");
        }
        var ids = new ArrayList<String>(items.size());
        for (Object item : items) {
            if (!(item instanceof String id)) {
                throw badRequest("every job id must be a string");
            }
            ids.add(id);
        }
        return ids;
    }

    private static Map<String, String> query(HttpExchange exchange) {
        String raw = exchange.getRequestURI().getRawQuery();
        var query = new LinkedHashMap<String, String>();
        if (raw == null || raw.isEmpty()) {
            return query;
        }
        for (String pair : raw.split("&")) {
            int equals = pair.indexOf('=');
            String name = decode(equals < 0 ? pair : pair.substring(0, equals));
            String value = equals < 0 ? "" : decode(pair.substring(equals + 1));
            query.putIfAbsent(name, value);
        }
        return query;
    }

    private static String decode(String raw) {
        try {
            return URLDecoder.decode(raw, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw badRequest("malformed URL encoding: " + raw);
        }
    }

    private static DashboardApiException badRequest(String message) {
        return new DashboardApiException(DashboardApiException.Reason.BAD_REQUEST, message);
    }

    // ------------------------------------------------------------------ live updates

    /**
     * Streams the overview as server-sent events: one {@code overview} event at once, then one each
     * time a count changes, until the client goes away or the dashboard closes. With a {@code job}
     * query parameter it also follows that job: one {@code job} event at once, then one each time the
     * job changes, reports progress or logs.
     */
    private void streamEvents(HttpExchange exchange) throws IOException {
        JobFollower follower = follower(exchange);
        // The overview's interval is also how often a followed job is read.
        Duration wait = follower == null || liveUpdates.interval().compareTo(KEEP_ALIVE) > 0
                ? KEEP_ALIVE
                : liveUpdates.interval();
        var headers = exchange.getResponseHeaders();
        headers.set("Content-Type", "text/event-stream; charset=utf-8");
        headers.set("Cache-Control", "no-store");
        // Asks proxies such as nginx not to buffer the stream.
        headers.set("X-Accel-Buffering", "no");
        exchange.sendResponseHeaders(200, 0);
        long seen = liveUpdates.listen();
        try (OutputStream out = exchange.getResponseBody()) {
            write(out, "retry: 3000\n\n");
            sendOverview(out, currentOverview());
            sendJobUpdate(out, follower);
            long lastSent = System.nanoTime();
            while (!liveUpdates.isClosed()) {
                LiveUpdates.Update update = liveUpdates.awaitAfter(seen, wait);
                if (liveUpdates.isClosed()) {
                    break;
                }
                boolean sent = update != null;
                if (update != null) {
                    seen = update.sequence();
                    sendOverview(out, update.overview());
                }
                sent |= sendJobUpdate(out, follower);
                if (!sent && System.nanoTime() - lastSent >= KEEP_ALIVE.toNanos()) {
                    write(out, ": keep-alive\n\n");
                    sent = true;
                }
                if (sent) {
                    lastSent = System.nanoTime();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            liveUpdates.stopListening();
        }
    }

    /**
     * Returns the follower of the job the client asks for, or {@code null} if it asks for none. The
     * client gives the last log line it has in the {@code after} parameter. When a browser reconnects
     * by itself it repeats the URL, and the {@code Last-Event-ID} header has the last line it got.
     */
    private JobFollower follower(HttpExchange exchange) {
        var request = new Request(exchange, Map.of(), query(exchange));
        String jobId = request.query().get("job");
        if (jobId == null || jobId.isEmpty()) {
            return null;
        }
        try {
            JobId.parse(jobId);
        } catch (IllegalArgumentException e) {
            throw badRequest("not a job id: " + jobId);
        }
        long after = request.longQuery("after", 0);
        String lastEventId = exchange.getRequestHeaders().getFirst("Last-Event-ID");
        if (lastEventId != null) {
            try {
                after = Math.max(after, Long.parseLong(lastEventId.strip()));
            } catch (NumberFormatException e) {
                // Not an id this stream sent.
            }
        }
        return new JobFollower(api, jobId, Math.max(0, after));
    }

    /** Sends what changed about the followed job, if anything did. */
    private boolean sendJobUpdate(OutputStream out, JobFollower follower) throws IOException {
        Optional<JobUpdate> update = follower == null ? Optional.empty() : follower.poll();
        if (update.isPresent()) {
            write(out, "id: " + follower.lastSequence() + "\nevent: job\ndata: " + jsonMapper.toJson(update.get())
                    + "\n\n");
        }
        return update.isPresent();
    }

    private Overview currentOverview() {
        try {
            return api.overview();
        } catch (RuntimeException e) {
            LOG.warn("Milau dashboard could not read the overview", e);
            return null;
        }
    }

    private void sendOverview(OutputStream out, Overview overview) throws IOException {
        if (overview != null) {
            // Compact JSON has no line breaks, so it fits one data line.
            write(out, "event: overview\ndata: " + jsonMapper.toJson(overview) + "\n\n");
        }
    }

    private static void write(OutputStream out, String text) throws IOException {
        out.write(text.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    // ------------------------------------------------------------------ responses

    /** The JSON body of every error. */
    private record ErrorBody(int status, String error) {
    }

    private boolean requireMethod(HttpExchange exchange, String... methods) throws IOException {
        if (Arrays.asList(methods).contains(exchange.getRequestMethod())) {
            return true;
        }
        exchange.getResponseHeaders().set("Allow", String.join(", ", methods));
        sendError(exchange, 405, exchange.getRequestMethod() + " is not allowed here");
        return false;
    }

    private void sendError(HttpExchange exchange, int status, String message) throws IOException {
        sendJson(exchange, status, new ErrorBody(status, Objects.requireNonNullElse(message, "")));
    }

    private void sendJson(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = jsonMapper.toJson(body).getBytes(StandardCharsets.UTF_8);
        var headers = exchange.getResponseHeaders();
        headers.set("Content-Type", "application/json; charset=utf-8");
        headers.set("Cache-Control", "no-store");
        if ("HEAD".equals(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
