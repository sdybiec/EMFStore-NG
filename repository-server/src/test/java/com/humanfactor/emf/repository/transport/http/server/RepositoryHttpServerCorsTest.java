package com.humanfactor.emf.repository.transport.http.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * CORS + preflight behaviour of {@link RepositoryHttpServer} (ADR 0015 phase 0.1): a browser SPA on an allow-listed
 * {@code Origin} can call the API cross-origin, and {@code OPTIONS} preflight is answered. Drives {@code handle()} over
 * an in-memory {@link ServerExchange} (no socket), so it asserts the exact response headers.
 */
class RepositoryHttpServerCorsTest {

    private static final String APP = "https://app.example";

    private RepositoryHttpServer server(String... allowedOrigins) {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("admin", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(service, sessions,
                new AclAuthorizationStrategy(new InMemoryAclStore()));
        RepositoryHttpServer server = new RepositoryHttpServer(secured, sessions, 0); // constructed, never started
        if (allowedOrigins.length > 0) {
            server.withAllowedOrigins(allowedOrigins);
        }
        return server;
    }

    @Test
    void noAllowlistEmitsNoCorsHeaders() throws Exception {
        CorsExchange ex = new CorsExchange("GET", "/metrics").origin(APP);
        server().handle(ex); // no withAllowedOrigins ⇒ same-origin only (secure default)

        assertEquals(200, ex.status);
        assertNull(ex.responseHeaders.get("Access-Control-Allow-Origin"), "same-origin default emits no CORS headers");
    }

    @Test
    void anAllowlistedOriginGetsTheCorsHeaders() throws Exception {
        CorsExchange ex = new CorsExchange("GET", "/metrics").origin(APP);
        server(APP).handle(ex);

        assertEquals(200, ex.status);
        assertEquals(APP, ex.responseHeaders.get("Access-Control-Allow-Origin"), "the Origin is echoed, never '*'");
        assertEquals("Origin", ex.responseHeaders.get("Vary"));
        String methods = ex.responseHeaders.get("Access-Control-Allow-Methods");
        assertTrue(methods.contains("GET") && methods.contains("POST") && methods.contains("PUT")
                && methods.contains("DELETE") && methods.contains("OPTIONS"), methods);
        String allowHeaders = ex.responseHeaders.get("Access-Control-Allow-Headers");
        assertTrue(allowHeaders.contains("X-Session-Id") && allowHeaders.contains("X-Idempotency-Key"), allowHeaders);
        assertTrue(ex.responseHeaders.get("Access-Control-Expose-Headers").contains("X-Quota-Scope"),
                "JS must be able to read the quota-scope header on a 402");
        assertEquals("600", ex.responseHeaders.get("Access-Control-Max-Age"));
    }

    @Test
    void aNonAllowlistedOriginGetsNoCorsHeaders() throws Exception {
        CorsExchange ex = new CorsExchange("GET", "/metrics").origin("https://evil.example");
        server(APP).handle(ex);

        assertEquals(200, ex.status); // the request still serves...
        assertNull(ex.responseHeaders.get("Access-Control-Allow-Origin"), "...but with no CORS grant — the browser blocks it");
    }

    @Test
    void optionsPreflightIsAnsweredWithoutRoutingOrAuth() throws Exception {
        // A preflight to an authenticated route: it must be 204 with CORS headers and must NOT hit auth (no 401) or
        // routing (no 400) — it is short-circuited before both.
        CorsExchange ex = new CorsExchange("OPTIONS", "/projects/p1/events").origin(APP);
        server(APP).handle(ex);

        assertEquals(204, ex.status);
        assertEquals(APP, ex.responseHeaders.get("Access-Control-Allow-Origin"));
        assertEquals(0, ex.out.size(), "preflight has an empty body");
        assertTrue(ex.closed, "the exchange is closed");
    }

    @Test
    void optionsWithoutAllowlistIsStill204ButUngranted() throws Exception {
        CorsExchange ex = new CorsExchange("OPTIONS", "/projects/p1/events").origin(APP);
        server().handle(ex); // no allowlist

        assertEquals(204, ex.status); // preflight is cheap and unauthenticated regardless
        assertNull(ex.responseHeaders.get("Access-Control-Allow-Origin"), "no grant ⇒ the browser rejects the preflight");
    }

    /** An in-memory {@link ServerExchange} that lets a test set request headers (Origin) and read the response. */
    private static final class CorsExchange implements ServerExchange {
        private final String method;
        private final String path;
        private final Map<String, String> requestHeaders = new HashMap<>();
        final Map<String, String> responseHeaders = new HashMap<>();
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        int status = -1;
        boolean closed;

        CorsExchange(String method, String path) {
            this.method = method;
            this.path = path;
        }

        CorsExchange origin(String origin) {
            requestHeaders.put("Origin", origin);
            return this;
        }

        @Override public String method() { return method; }
        @Override public String path() { return path; }
        @Override public String rawQuery() { return null; }
        @Override public String requestHeader(String name) { return requestHeaders.get(name); }
        @Override public String remoteAddress() { return "127.0.0.1"; }
        @Override public InputStream requestBody() { return new ByteArrayInputStream(new byte[0]); }
        @Override public void setResponseHeader(String name, String value) { responseHeaders.put(name, value); }

        @Override
        public OutputStream beginResponse(int status, long length) {
            this.status = status;
            return out;
        }

        @Override public void close() { closed = true; }
    }
}
