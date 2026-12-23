package io.github.kigsmtua.milau.dashboard;

import com.sun.net.httpserver.BasicAuthenticator;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpServer;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.dashboard.api.DashboardApi;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The Milau dashboard: a small web server, embedded in your application or run on its own, that
 * serves a single-page UI and the JSON REST API behind it, with server-sent events for live counts.
 *
 * <pre>{@code
 * try (MilauDashboard dashboard = MilauDashboard.builder(storage)
 *         .port(8000)
 *         .basicAuth("admin", System.getenv("MILAU_DASHBOARD_PASSWORD"))
 *         .build()
 *         .start()) {
 *     // open dashboard.uri() in a browser
 * }
 * }</pre>
 *
 * <p>It runs on the JDK's built-in HTTP server and needs no other web stack. Every request runs on
 * its own virtual thread. The UI shows the jobs in each state, page by page, each job's state history
 * and failure, lets you requeue and delete jobs, trigger and delete recurring jobs, and shows the
 * background job servers. {@link DashboardApi} is the same API without HTTP, for a framework to serve
 * its own way.
 *
 * <p>By default the dashboard listens on {@code 127.0.0.1:8000}, so only the local machine reaches
 * it, without authentication, and allows changes. To reach it from elsewhere, {@linkplain
 * Builder#host listen on another address}, turn on {@linkplain Builder#basicAuth basic
 * authentication}, and serve it over TLS through a reverse proxy, since basic authentication sends
 * the password with every request. {@linkplain Builder#readOnly(boolean) Read-only mode} refuses every
 * change.
 *
 * <p>Without basic authentication the dashboard answers only requests addressed to a loopback name,
 * {@code localhost}, {@code 127.0.0.1} or {@code [::1]}, to the address it listens on, or to one of the {@linkplain
 * Builder#allowedHosts allowed hosts}, so a web page whose own host name resolves to this machine
 * cannot read or change jobs through the visitor's browser.
 *
 * <p>The REST API is described in {@code docs/dashboard.md}.
 */
public final class MilauDashboard implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(MilauDashboard.class);

    /** The port the dashboard listens on unless told otherwise. */
    public static final int DEFAULT_PORT = 8000;

    /** The address the dashboard listens on unless told otherwise: the local machine only. */
    public static final String DEFAULT_HOST = "127.0.0.1";

    private static final Set<String> LOOPBACK_HOSTS =
            Set.of("localhost", "127.0.0.1", DashboardHandler.hostName("[::1]"));

    private static final Pattern CONTEXT_PATH = Pattern.compile("/(?:[A-Za-z0-9._~-]+/)*");

    private final DashboardApi api;
    private final JsonMapper jsonMapper;
    private final String host;
    private final int requestedPort;
    private final String contextPath;
    private final String username;
    private final byte[] passwordDigest;
    private final Set<String> allowedHosts;
    private final Duration liveUpdateInterval;
    private final ReentrantLock lock = new ReentrantLock();

    // Guarded by lock.
    private HttpServer server;
    private ExecutorService executor;
    private LiveUpdates liveUpdates;
    private boolean started;
    private boolean closed;

    private MilauDashboard(Builder builder) {
        this.jsonMapper = builder.jsonMapper;
        this.api = new DashboardApi(builder.storage, builder.jsonMapper, builder.clock, builder.readOnly);
        this.host = builder.host;
        this.requestedPort = builder.port;
        this.contextPath = builder.contextPath;
        this.username = builder.username;
        this.passwordDigest = builder.password == null ? null : sha256(builder.password);
        this.allowedHosts = Set.copyOf(builder.allowedHosts);
        this.liveUpdateInterval = builder.liveUpdateInterval;
    }

    /**
     * Starts building a dashboard over a storage.
     *
     * @param storage where the jobs are; a {@link io.github.kigsmtua.milau.core.storage.RecurringJobStorage}
     *     also shows recurring jobs
     * @return a builder with the defaults
     */
    public static Builder builder(JobStorage storage) {
        return new Builder(storage);
    }

    /**
     * Starts listening.
     *
     * @return this dashboard, listening
     * @throws UncheckedIOException if the address cannot be bound, for example because the port is in
     *     use
     * @throws IllegalStateException if the dashboard was started before
     */
    public MilauDashboard start() {
        lock.lock();
        try {
            if (started) {
                throw new IllegalStateException("the dashboard was started before; build a new one");
            }
            started = true;
            InetSocketAddress address = new InetSocketAddress(InetAddress.getByName(host), requestedPort);
            server = HttpServer.create(address, 0);
            executor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("milau-dashboard-", 0).factory());
            server.setExecutor(executor);
            liveUpdates = new LiveUpdates(api::overview, liveUpdateInterval);
            var assets = new StaticAssets(MilauDashboard.class.getClassLoader());
            HttpContext context = server.createContext(
                    contextPath.equals("/") ? "/" : contextPath.substring(0, contextPath.length() - 1),
                    new DashboardHandler(api, jsonMapper, assets, liveUpdates, contextPath, username == null
                            ? hostsAnswered(address.getAddress())
                            : null));
            if (username != null) {
                context.setAuthenticator(new Authenticator());
            }
            liveUpdates.start();
            server.start();
            LOG.info("Milau dashboard on {}{}{}", uri(), username == null ? "" : ", with basic authentication",
                    api.isReadOnly() ? ", read-only" : "");
            if (!assets.present()) {
                LOG.warn("Milau dashboard: the UI is not on the classpath, so only the REST API is served");
            }
            if (username == null && !address.getAddress().isLoopbackAddress()) {
                LOG.warn("Milau dashboard listens on {} without authentication: anyone who reaches it can change jobs",
                        address);
            }
            return this;
        } catch (UnknownHostException e) {
            stop();
            throw new IllegalArgumentException("unknown dashboard host: " + host, e);
        } catch (IOException e) {
            stop();
            throw new UncheckedIOException("cannot listen on " + host + ":" + requestedPort, e);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns the port the dashboard listens on: the one asked for, or the one the system chose for
     * port 0.
     *
     * @return the port
     * @throws IllegalStateException if the dashboard is not listening
     */
    public int port() {
        lock.lock();
        try {
            if (server == null || closed) {
                throw new IllegalStateException("the dashboard is not listening");
            }
            return server.getAddress().getPort();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns the URL of the dashboard's UI, such as {@code http://127.0.0.1:8000/}.
     *
     * @return the URL
     * @throws IllegalStateException if the dashboard is not listening
     */
    public URI uri() {
        lock.lock();
        try {
            int port = port();
            InetAddress address = server.getAddress().getAddress();
            String hostName = address.isAnyLocalAddress() ? "localhost" : literal(address);
            return URI.create("http://" + hostName + ":" + port + contextPath);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns the API the dashboard serves, to call it directly.
     *
     * @return the API
     */
    public DashboardApi api() {
        return api;
    }

    /**
     * Stops listening: closes the open live-update streams, gives requests in progress a second to
     * finish and frees the port. Does nothing if the dashboard is closed or was never started.
     */
    @Override
    public void close() {
        lock.lock();
        try {
            if (!closed) {
                closed = true;
                stop();
                if (started) {
                    LOG.info("Milau dashboard stopped");
                }
            }
        } finally {
            lock.unlock();
        }
    }

    private void stop() {
        if (liveUpdates != null) {
            liveUpdates.close();
        }
        if (server != null) {
            server.stop(1);
        }
        if (executor != null) {
            executor.shutdown();
            try {
                if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                    executor.shutdownNow();
                }
            } catch (InterruptedException e) {
                executor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Checks basic credentials in constant time, so timing does not reveal how much of them matched. */
    private final class Authenticator extends BasicAuthenticator {

        Authenticator() {
            super("Milau dashboard", StandardCharsets.UTF_8);
        }

        @Override
        public boolean checkCredentials(String givenUsername, String givenPassword) {
            boolean userMatches = MessageDigest.isEqual(sha256(givenUsername), sha256(username));
            boolean passwordMatches = MessageDigest.isEqual(sha256(givenPassword), passwordDigest);
            return userMatches & passwordMatches;
        }
    }

    private Set<String> hostsAnswered(InetAddress bound) {
        var hosts = new LinkedHashSet<>(LOOPBACK_HOSTS);
        hosts.addAll(allowedHosts);
        if (!bound.isAnyLocalAddress()) {
            hosts.add(DashboardHandler.hostName(literal(bound)));
        }
        return hosts;
    }

    private static String literal(InetAddress address) {
        String literal = address.getHostAddress();
        return literal.contains(":") ? "[" + literal + "]" : literal;
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JVM has SHA-256", e);
        }
    }

    /** Configures a {@link MilauDashboard}. Not thread-safe. */
    public static final class Builder {

        private final JobStorage storage;
        private String host = DEFAULT_HOST;
        private int port = DEFAULT_PORT;
        private String contextPath = "/";
        private String username;
        private String password;
        private boolean readOnly;
        private final Set<String> allowedHosts = new LinkedHashSet<>();
        private Duration liveUpdateInterval = Duration.ofSeconds(2);
        private JsonMapper jsonMapper = new JacksonJsonMapper();
        private Clock clock = Clock.systemUTC();

        private Builder(JobStorage storage) {
            this.storage = Objects.requireNonNull(storage, "storage");
        }

        /**
         * Sets the address to listen on: a host name or IP address, such as {@code 0.0.0.0} for every
         * interface. Default {@value MilauDashboard#DEFAULT_HOST}, the local machine only.
         *
         * @param newHost the host
         * @return this builder
         */
        public Builder host(String newHost) {
            Objects.requireNonNull(newHost, "host");
            if (newHost.isBlank()) {
                throw new IllegalArgumentException("host must not be blank");
            }
            this.host = newHost;
            return this;
        }

        /**
         * Sets the port to listen on. Default {@value MilauDashboard#DEFAULT_PORT}; 0 lets the system
         * choose a free one, which {@link MilauDashboard#port()} then returns.
         *
         * @param newPort 0 to 65535
         * @return this builder
         */
        public Builder port(int newPort) {
            if (newPort < 0 || newPort > 65_535) {
                throw new IllegalArgumentException("port must be 0 to 65535, got " + newPort);
            }
            this.port = newPort;
            return this;
        }

        /**
         * Sets the path the dashboard is served under, such as {@code /milau/} behind a reverse proxy
         * that forwards that path. Default {@code /}.
         *
         * @param newContextPath a path that starts and ends with {@code /}
         * @return this builder
         */
        public Builder contextPath(String newContextPath) {
            Objects.requireNonNull(newContextPath, "contextPath");
            if (!CONTEXT_PATH.matcher(newContextPath).matches()) {
                throw new IllegalArgumentException(
                        "contextPath must start and end with / and hold only URL-safe segments, got " + newContextPath);
            }
            this.contextPath = newContextPath;
            return this;
        }

        /**
         * Requires HTTP basic authentication with one username and password for the UI and the API.
         * Basic authentication sends the password with every request, so serve the dashboard over TLS
         * when it is reached over a network.
         *
         * @param newUsername the username, without a colon
         * @param newPassword the password
         * @return this builder
         */
        public Builder basicAuth(String newUsername, String newPassword) {
            Objects.requireNonNull(newUsername, "username");
            Objects.requireNonNull(newPassword, "password");
            if (newUsername.isBlank() || newUsername.contains(":")) {
                throw new IllegalArgumentException("username must not be blank or contain a colon");
            }
            if (newPassword.isEmpty()) {
                throw new IllegalArgumentException("password must not be empty");
            }
            this.username = newUsername;
            this.password = newPassword;
            return this;
        }

        /**
         * Adds host names the dashboard answers for without basic authentication, besides
         * {@code localhost}, {@code 127.0.0.1}, {@code [::1]} and the address it listens on: such as the name a reverse proxy on
         * the same machine forwards in the {@code Host} header. A request whose {@code Host} names
         * another host is refused with HTTP 421, whatever its port. With {@linkplain #basicAuth basic
         * authentication} every host is answered.
         *
         * @param hosts host names or IP addresses, without a port
         * @return this builder
         */
        public Builder allowedHosts(String... hosts) {
            Objects.requireNonNull(hosts, "hosts");
            for (String host : hosts) {
                Objects.requireNonNull(host, "host");
                String name = host.strip();
                int colon = name.indexOf(':');
                boolean port = name.startsWith("[") ? !name.endsWith("]") : colon >= 0 && colon == name.lastIndexOf(':');
                if (name.isEmpty() || port) {
                    throw new IllegalArgumentException("an allowed host is a host name without a port, got '" + host + "'");
                }
                allowedHosts.add(DashboardHandler.hostName(name));
            }
            return this;
        }

        /**
         * Sets whether to refuse every change: requeueing and deleting jobs, and triggering and deleting
         * recurring jobs. The UI then hides those actions. Default {@code false}.
         *
         * @param newReadOnly whether the dashboard is read-only
         * @return this builder
         */
        public Builder readOnly(boolean newReadOnly) {
            this.readOnly = newReadOnly;
            return this;
        }

        /**
         * Sets how often the counts, and a job whose page is open, are read for the live updates while
         * a browser has the dashboard open. Default 2 seconds.
         *
         * @param newInterval at least 100 milliseconds
         * @return this builder
         */
        public Builder liveUpdateInterval(Duration newInterval) {
            Objects.requireNonNull(newInterval, "liveUpdateInterval");
            if (newInterval.compareTo(Duration.ofMillis(100)) < 0) {
                throw new IllegalArgumentException("liveUpdateInterval must be at least 100ms, got " + newInterval);
            }
            this.liveUpdateInterval = newInterval;
            return this;
        }

        /**
         * Sets the JSON mapper that writes the API's answers and reads job arguments. Default
         * {@link JacksonJsonMapper}.
         *
         * @param newJsonMapper the mapper
         * @return this builder
         */
        public Builder jsonMapper(JsonMapper newJsonMapper) {
            this.jsonMapper = Objects.requireNonNull(newJsonMapper, "jsonMapper");
            return this;
        }

        /**
         * Sets the clock that stamps the overview and the runs of triggered recurring jobs. Default the
         * system clock.
         *
         * @param newClock the clock
         * @return this builder
         */
        public Builder clock(Clock newClock) {
            this.clock = Objects.requireNonNull(newClock, "clock");
            return this;
        }

        /**
         * Builds the dashboard. It listens once {@linkplain MilauDashboard#start() started}.
         *
         * @return the dashboard
         */
        public MilauDashboard build() {
            return new MilauDashboard(this);
        }
    }
}
