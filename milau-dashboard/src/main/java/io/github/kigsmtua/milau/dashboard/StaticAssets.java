package io.github.kigsmtua.milau.dashboard;

import com.sun.net.httpserver.HttpExchange;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;

/**
 * Serves the single-page UI that the build packs into the jar under {@value #ROOT}. Files are read
 * from the classpath once and kept in memory, with a gzip copy of the text ones.
 *
 * <p>The UI routes with the URL's fragment, so every page loads {@code index.html} from the
 * dashboard's root and no server-side fallback is needed. Vite gives the files under {@code assets/}
 * content-hashed names, so they are cached for good; {@code index.html} is revalidated on every load.
 */
final class StaticAssets {

    static final String ROOT = "io/github/kigsmtua/milau/dashboard/ui/";

    /** A path of plain segments: no empty, dot or dot-dot segment and no backslash. */
    private static final Pattern SAFE_PATH =
            Pattern.compile("(?:[A-Za-z0-9_@-][A-Za-z0-9._@-]*/)*[A-Za-z0-9_@-][A-Za-z0-9._@-]*");

    private static final Map<String, String> CONTENT_TYPES = Map.ofEntries(
            Map.entry("html", "text/html; charset=utf-8"),
            Map.entry("js", "text/javascript; charset=utf-8"),
            Map.entry("css", "text/css; charset=utf-8"),
            Map.entry("svg", "image/svg+xml"),
            Map.entry("json", "application/json"),
            Map.entry("png", "image/png"),
            Map.entry("ico", "image/x-icon"),
            Map.entry("woff2", "font/woff2"),
            Map.entry("txt", "text/plain; charset=utf-8"));

    /** A file ready to send. */
    private record Asset(byte[] body, byte[] gzipped, String contentType, String etag, boolean immutable) {
    }

    private final ClassLoader classLoader;
    private final Map<String, Asset> cache = new ConcurrentHashMap<>();

    StaticAssets(ClassLoader classLoader) {
        this.classLoader = classLoader;
    }

    /**
     * Tells whether the UI is on the classpath.
     *
     * @return {@code true} if {@code index.html} is
     */
    boolean present() {
        return find("index.html").isPresent();
    }

    /**
     * Answers a GET or HEAD for a path under the dashboard's root.
     *
     * @param exchange the exchange
     * @param path the path after the root, without its leading slash; empty for the root itself
     * @return {@code false} if there is no such file, and nothing was sent
     * @throws IOException if the response cannot be written
     */
    boolean serve(HttpExchange exchange, String path) throws IOException {
        String file = path.isEmpty() ? "index.html" : path;
        Optional<Asset> found = SAFE_PATH.matcher(file).matches() ? find(file) : Optional.empty();
        if (found.isEmpty()) {
            return false;
        }
        Asset asset = found.get();
        var headers = exchange.getResponseHeaders();
        headers.set("Content-Type", asset.contentType());
        headers.set("Cache-Control", asset.immutable() ? "public, max-age=31536000, immutable" : "no-cache");
        byte[] body = asset.body();
        String etag = asset.etag();
        if (asset.gzipped() != null) {
            headers.set("Vary", "Accept-Encoding");
            if (acceptsGzip(exchange)) {
                headers.set("Content-Encoding", "gzip");
                body = asset.gzipped();
                // Each encoding is its own representation, with its own entity tag.
                etag = etag.substring(0, etag.length() - 1) + "-gzip\"";
            }
        }
        headers.set("ETag", etag);
        if (etag.equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
            exchange.sendResponseHeaders(304, -1);
            return true;
        }
        boolean head = "HEAD".equals(exchange.getRequestMethod());
        if (head) {
            headers.set("Content-Length", Integer.toString(body.length));
            exchange.sendResponseHeaders(200, -1);
        } else {
            exchange.sendResponseHeaders(200, body.length);
            try (var out = exchange.getResponseBody()) {
                out.write(body);
            }
        }
        return true;
    }

    private Optional<Asset> find(String file) {
        // Only files that exist are kept, so requests for made-up paths cannot grow the cache.
        Asset cached = cache.get(file);
        if (cached != null) {
            return Optional.of(cached);
        }
        Optional<Asset> loaded = load(file);
        loaded.ifPresent(asset -> cache.putIfAbsent(file, asset));
        return loaded;
    }

    private Optional<Asset> load(String file) {
        try (InputStream in = classLoader.getResourceAsStream(ROOT + file)) {
            if (in == null) {
                return Optional.empty();
            }
            byte[] body = in.readAllBytes();
            String extension = file.substring(file.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
            String contentType = CONTENT_TYPES.getOrDefault(extension, "application/octet-stream");
            boolean text = contentType.startsWith("text/") || contentType.equals("image/svg+xml")
                    || contentType.equals("application/json");
            return Optional.of(new Asset(
                    body,
                    text && body.length > 512 ? gzip(body) : null,
                    contentType,
                    etag(body),
                    file.startsWith("assets/")));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read dashboard asset " + file, e);
        }
    }

    private static boolean acceptsGzip(HttpExchange exchange) {
        return exchange.getRequestHeaders().getOrDefault("Accept-Encoding", List.of()).stream()
                .anyMatch(value -> value.toLowerCase(Locale.ROOT).contains("gzip"));
    }

    private static byte[] gzip(byte[] body) throws IOException {
        var buffer = new ByteArrayOutputStream(body.length / 3);
        try (var out = new GZIPOutputStream(buffer)) {
            out.write(body);
        }
        return buffer.toByteArray();
    }

    private static String etag(byte[] body) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(body);
            return "\"" + HexFormat.of().formatHex(digest, 0, 16) + "\"";
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JVM has SHA-256", e);
        }
    }
}
