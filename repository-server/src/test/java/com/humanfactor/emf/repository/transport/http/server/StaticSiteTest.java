package com.humanfactor.emf.repository.transport.http.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAclStore;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.ServerExchange;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The static-SPA fallback of {@link RepositoryHttpServer} ({@link RepositoryHttpServer#withStaticUi}, ADR 0015 phase 5):
 * a built UI served at {@code /} off the same origin as the API. Drives {@code handle()} over an in-memory
 * {@link ServerExchange} (no socket), so it asserts the exact status, body, and content type — and that the UI is a
 * fallback that never shadows an API route.
 */
class StaticSiteTest {

    @TempDir
    Path ui;

    @BeforeEach
    void stageUi() throws Exception {
        Files.writeString(ui.resolve("index.html"), "<!doctype html><title>Vellum</title>");
        Files.createDirectories(ui.resolve("assets"));
        Files.writeString(ui.resolve("assets/app.js"), "console.log('spa')");
        Files.createDirectories(ui.resolve("engine"));
        Files.writeString(ui.resolve("engine/boot.bundle.js"), "/*engine*/");
    }

    private RepositoryHttpServer server(boolean withUi) {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("admin", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(service, sessions,
                new AclAuthorizationStrategy(new InMemoryAclStore()));
        RepositoryHttpServer server = new RepositoryHttpServer(secured, sessions, 0); // constructed, never started
        return withUi ? server.withStaticUi(ui) : server;
    }

    @Test
    void servesIndexHtmlAtRoot() throws Exception {
        Stub ex = new Stub("GET", "/");
        server(true).handle(ex);
        assertEquals(200, ex.status);
        assertEquals("text/html; charset=utf-8", ex.responseHeaders.get("Content-Type"));
        assertTrue(ex.body().contains("<title>Vellum</title>"));
    }

    @Test
    void servesNestedAssetsWithTheirContentType() throws Exception {
        Stub js = new Stub("GET", "/assets/app.js");
        server(true).handle(js);
        assertEquals(200, js.status);
        assertEquals("text/javascript; charset=utf-8", js.responseHeaders.get("Content-Type"));
        assertEquals("console.log('spa')", js.body());

        Stub engine = new Stub("GET", "/engine/boot.bundle.js");
        server(true).handle(engine);
        assertEquals(200, engine.status);
        assertEquals("text/javascript; charset=utf-8", engine.responseHeaders.get("Content-Type"));
    }

    @Test
    void aMissingAssetIsNotFound() throws Exception {
        Stub ex = new Stub("GET", "/assets/missing.js");
        server(true).handle(ex);
        assertEquals(400, ex.status, "a missing static file falls through to no-route (400), not a masked 200");
    }

    @Test
    void refusesPathTraversalOutsideTheRoot() throws Exception {
        Files.writeString(ui.getParent().resolve("secret.txt"), "top secret");
        Stub ex = new Stub("GET", "/../secret.txt");
        server(true).handle(ex);
        assertEquals(400, ex.status);
        assertFalse(ex.body().contains("top secret"), "a '../'-escaping path must not leak files above the UI root");
    }

    @Test
    void onlyServesGet() throws Exception {
        Stub ex = new Stub("POST", "/");
        server(true).handle(ex);
        assertEquals(400, ex.status, "the static UI is GET-only; POST / is not a route");
    }

    @Test
    void isOffByDefault() throws Exception {
        Stub ex = new Stub("GET", "/");
        server(false).handle(ex); // no withStaticUi
        assertEquals(400, ex.status, "without withStaticUi the server is API-only");
    }

    @Test
    void doesNotShadowAnApiRoute() throws Exception {
        // /metrics is a real (unauthenticated) API route; with the UI enabled it must still serve metrics, not a file.
        Stub ex = new Stub("GET", "/metrics");
        server(true).handle(ex);
        assertEquals(200, ex.status);
        assertTrue(ex.responseHeaders.get("Content-Type").startsWith("text/plain"), "the API route wins over the UI fallback");
        assertTrue(ex.body().contains("vellum_http_requests_total"));
    }

    /** An in-memory {@link ServerExchange} capturing the response for assertions. */
    private static final class Stub implements ServerExchange {
        private final String method;
        private final String path;
        final Map<String, String> responseHeaders = new HashMap<>();
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        int status = -1;

        Stub(String method, String path) {
            this.method = method;
            this.path = path;
        }

        String body() {
            return out.toString(StandardCharsets.UTF_8);
        }

        @Override public String method() { return method; }
        @Override public String path() { return path; }
        @Override public String rawQuery() { return null; }
        @Override public String requestHeader(String name) { return null; }
        @Override public String remoteAddress() { return "127.0.0.1"; }
        @Override public InputStream requestBody() { return new ByteArrayInputStream(new byte[0]); }
        @Override public void setResponseHeader(String name, String value) { responseHeaders.put(name, value); }

        @Override
        public OutputStream beginResponse(int status, long length) {
            this.status = status;
            return out;
        }

        @Override public void close() { }
    }
}
