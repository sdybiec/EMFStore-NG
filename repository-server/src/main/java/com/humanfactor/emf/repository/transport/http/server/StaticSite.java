package com.humanfactor.emf.repository.transport.http.server;

import com.humanfactor.emf.repository.transport.ServerExchange;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

/**
 * Serves a built single-page app's static files at {@code /}, from the <em>same origin</em> as the API (ADR 0015
 * phase 5). This is how the web-tech desktop host serves its bundled UI: the SPA uses absolute asset paths
 * ({@code /assets/…}, {@code /engine/…}) and its offline-engine Web Worker needs a secure context (OPFS) — neither of
 * which works from a {@code file://} load, but both of which work when the loopback server serves the app at
 * {@code http://127.0.0.1:PORT/}. Same-origin also means no CORS and no cross-origin handoff: the SPA's API base is just
 * its own origin.
 *
 * <p>It is opt-in ({@link RepositoryHttpServer#withStaticUi}), read-only, unauthenticated (the HTML/JS/CSS are public
 * assets; the API they call is still session-gated), reached only as a <em>fallback</em> after every API route has
 * declined (so it can never shadow an endpoint), and path-traversal-safe (a request that resolves outside the root is
 * treated as not-found).
 */
public final class StaticSite {

    private final Path root;

    public StaticSite(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    /**
     * Serves the file backing GET {@code path}: {@code /} (and the empty path) map to {@code index.html}, any other path
     * to the file at that path under the root. Returns {@code true} once it has written a response, or {@code false} when
     * no file matched (a traversal attempt, or a missing asset) so the caller can fall through to its own 404.
     */
    boolean serve(ServerExchange ex, String path) throws IOException {
        String rel = (path == null || path.equals("/") || path.isEmpty()) ? "index.html" : path.replaceFirst("^/+", "");
        Path resolved = root.resolve(rel).normalize();
        // Path-traversal guard: a "../"-escaping path resolves outside the root — refuse (treat as not found).
        if (!resolved.startsWith(root) || !Files.isRegularFile(resolved)) {
            return false;
        }
        byte[] bytes = Files.readAllBytes(resolved);
        ex.setResponseHeader("Content-Type", contentType(rel));
        try (OutputStream os = ex.beginResponse(200, bytes.length)) {
            os.write(bytes);
        }
        return true;
    }

    /** The MIME type for a filename by extension; {@code application/octet-stream} for anything unrecognized. */
    private static String contentType(String name) {
        int dot = name.lastIndexOf('.');
        String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
        return MIME.getOrDefault(ext, "application/octet-stream");
    }

    private static final Map<String, String> MIME = Map.ofEntries(
            Map.entry("html", "text/html; charset=utf-8"),
            Map.entry("js", "text/javascript; charset=utf-8"),
            Map.entry("mjs", "text/javascript; charset=utf-8"),
            Map.entry("css", "text/css; charset=utf-8"),
            Map.entry("json", "application/json; charset=utf-8"),
            Map.entry("map", "application/json; charset=utf-8"),
            Map.entry("svg", "image/svg+xml"),
            Map.entry("png", "image/png"),
            Map.entry("jpg", "image/jpeg"),
            Map.entry("ico", "image/x-icon"),
            Map.entry("wasm", "application/wasm"),
            Map.entry("woff2", "font/woff2"),
            Map.entry("txt", "text/plain; charset=utf-8"));
}
