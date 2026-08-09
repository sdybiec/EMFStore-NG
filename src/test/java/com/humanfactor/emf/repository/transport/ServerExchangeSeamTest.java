package com.humanfactor.emf.repository.transport;

import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAclStore;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proves the {@link ServerExchange} seam decouples the request handler from the JDK HTTP provider: the same
 * {@link RepositoryHttpServer#handle} routing runs against an in-memory {@link ServerExchange} with no
 * {@code com.sun.net.httpserver} involvement — the prerequisite for binding an embedded server (Jetty, ...).
 */
class ServerExchangeSeamTest {

    private RepositoryHttpServer server() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("admin", "pw");
        SessionManager sessions = new SessionManager(users);
        var service = new RepositoryService(new InMemoryPersistenceProvider());
        var secured = new SecuredRepositoryService(service, sessions,
                new AclAuthorizationStrategy(new InMemoryAclStore()));
        return new RepositoryHttpServer(secured, sessions, 0); // constructed, never started — we drive handle() directly
    }

    @Test
    void loginRoutesOverAnInMemoryExchange() throws Exception {
        FakeExchange ex = new FakeExchange("POST", "/login", null,
                "{\"username\":\"admin\",\"password\":\"pw\"}");
        server().handle(ex);

        assertEquals(200, ex.status);
        assertTrue(ex.bodyString().contains("sessionId"), ex.bodyString());
        assertTrue(ex.responseHeaders.get("Content-Type").contains("application/json"));
        assertTrue(ex.closed, "the handler closes the exchange");
    }

    @Test
    void metricsRoutesOverAnInMemoryExchange() throws Exception {
        FakeExchange ex = new FakeExchange("GET", "/metrics", null, "");
        server().handle(ex);

        assertEquals(200, ex.status);
        assertTrue(ex.bodyString().contains("vellum_http_requests_total"), ex.bodyString());
    }

    @Test
    void anUnknownRouteIsA400OverTheSeam() throws Exception {
        FakeExchange ex = new FakeExchange("GET", "/nope", null, "");
        server().handle(ex);
        assertEquals(400, ex.status); // IllegalArgumentException("no route") → 400
    }

    @Test
    void aHandlerOnlyServerRoutesButBindsNoSocket() throws Exception {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("admin", "pw");
        SessionManager sessions = new SessionManager(users);
        var service = new RepositoryService(new InMemoryPersistenceProvider());
        var secured = new SecuredRepositoryService(service, sessions,
                new AclAuthorizationStrategy(new InMemoryAclStore()));
        RepositoryHttpServer handlerOnly = RepositoryHttpServer.handler(secured, sessions);

        // It routes over the seam...
        FakeExchange ex = new FakeExchange("POST", "/login", null, "{\"username\":\"admin\",\"password\":\"pw\"}");
        handlerOnly.handle(ex);
        assertEquals(200, ex.status);

        // ...but has no JDK socket: start()/port() throw, stop() is a harmless no-op.
        assertThrows(IllegalStateException.class, handlerOnly::start);
        assertThrows(IllegalStateException.class, handlerOnly::port);
        handlerOnly.stop();
    }

    @Test
    void theAdminServerAlsoRoutesOverTheSeam() throws Exception {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("op", "pw");
        SessionManager sessions = new SessionManager(users);
        var api = new com.humanfactor.emf.repository.admin.AdminControlApi(sessions, java.util.Set.of("op"),
                new com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog());
        var admin = new com.humanfactor.emf.repository.transport.http.server.AdminHttpServer(api, sessions, 0);

        FakeExchange ex = new FakeExchange("POST", "/login", null, "{\"username\":\"op\",\"password\":\"pw\"}");
        admin.handle(ex);

        assertEquals(200, ex.status);
        assertTrue(ex.bodyString().contains("sessionId"), ex.bodyString());
    }

    /** A pure in-memory {@link ServerExchange} — no JDK HTTP types — capturing the response for assertions. */
    private static final class FakeExchange implements ServerExchange {
        private final String method;
        private final String path;
        private final String rawQuery;
        private final byte[] body;
        private final Map<String, String> requestHeaders = new HashMap<>();
        final Map<String, String> responseHeaders = new HashMap<>();
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        int status = -1;
        boolean closed;

        FakeExchange(String method, String path, String rawQuery, String body) {
            this.method = method;
            this.path = path;
            this.rawQuery = rawQuery;
            this.body = body.getBytes(StandardCharsets.UTF_8);
        }

        @Override public String method() { return method; }
        @Override public String path() { return path; }
        @Override public String rawQuery() { return rawQuery; }
        @Override public String requestHeader(String name) { return requestHeaders.get(name); }
        @Override public String remoteAddress() { return "127.0.0.1"; }
        @Override public InputStream requestBody() { return new ByteArrayInputStream(body); }
        @Override public void setResponseHeader(String name, String value) { responseHeaders.put(name, value); }

        @Override
        public OutputStream beginResponse(int status, long length) {
            this.status = status;
            return out;
        }

        @Override public void close() { closed = true; }

        String bodyString() { return out.toString(StandardCharsets.UTF_8); }
    }
}
