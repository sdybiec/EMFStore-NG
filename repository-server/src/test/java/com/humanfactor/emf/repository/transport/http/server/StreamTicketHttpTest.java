package com.humanfactor.emf.repository.transport.http.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.InMemoryAclStore;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.Json;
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
 * Stream-ticket mint endpoint ({@code POST /stream-tickets}) and stream session resolution (ADR 0015 phases 0.2/0.3):
 * a browser mints a ticket with its session header, then authenticates the SSE / presence stream with {@code ?ticket=}
 * instead of the (unsettable) {@code X-Session-Id} header. Drives {@code handle()} / {@code resolveStreamSession} over
 * an in-memory {@link ServerExchange}.
 */
class StreamTicketHttpTest {

    private final SessionManager sessions =
            new SessionManager(new InMemoryAuthenticationStrategy().addUser("admin", "pw"));

    private RepositoryHttpServer server() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(service, sessions,
                new AclAuthorizationStrategy(new InMemoryAclStore()));
        return new RepositoryHttpServer(secured, sessions, 0);
    }

    @Test
    void mintRequiresALiveSessionAndReturnsATicket() throws Exception {
        RepositoryHttpServer server = server();
        String sessionId = login(server);

        FakeExchange ex = new FakeExchange("POST", "/stream-tickets", "{}").header("X-Session-Id", sessionId);
        server.handle(ex);

        assertEquals(200, ex.status);
        Map<String, Object> body = Json.parseObject(ex.bodyString());
        assertTrue(body.get("ticket") instanceof String s && !s.isEmpty(), ex.bodyString());
        assertTrue(body.containsKey("expiresInSeconds"), ex.bodyString());
    }

    @Test
    void mintWithoutASessionIs401() throws Exception {
        FakeExchange ex = new FakeExchange("POST", "/stream-tickets", "{}"); // no X-Session-Id
        server().handle(ex);
        assertEquals(401, ex.status);
    }

    @Test
    void resolveStreamSessionUsesTheHeaderWhenPresent() {
        SessionId resolved = server().resolveStreamSession(
                new FakeExchange("GET", "/x", "").header("X-Session-Id", "sess-header"), Map.of(), "p1");
        assertEquals(new SessionId("sess-header"), resolved);
    }

    @Test
    void resolveStreamSessionRedeemsATicketWhenNoHeader() {
        StreamTicketStore store = new StreamTicketStore();
        RepositoryHttpServer server = server().withStreamTickets(store);
        String ticket = store.mint(new SessionId("sess-ticket"), "p1");

        SessionId resolved = server.resolveStreamSession(
                new FakeExchange("GET", "/x", ""), Map.of("ticket", ticket), "p1");
        assertEquals(new SessionId("sess-ticket"), resolved);
    }

    @Test
    void resolveStreamSessionRejectsATicketMintedForAnotherProject() {
        StreamTicketStore store = new StreamTicketStore();
        RepositoryHttpServer server = server().withStreamTickets(store);
        String ticket = store.mint(new SessionId("sess-ticket"), "p1");

        assertThrows(AuthenticationException.class, () -> server.resolveStreamSession(
                new FakeExchange("GET", "/x", ""), Map.of("ticket", ticket), "other-project"));
    }

    @Test
    void resolveStreamSessionRejectsMissingCredentials() {
        assertThrows(AuthenticationException.class, () -> server().resolveStreamSession(
                new FakeExchange("GET", "/x", ""), Map.of(), "p1"));
    }

    private String login(RepositoryHttpServer server) throws Exception {
        FakeExchange ex = new FakeExchange("POST", "/login", "{\"username\":\"admin\",\"password\":\"pw\"}");
        server.handle(ex);
        assertEquals(200, ex.status, ex.bodyString());
        return (String) Json.parseObject(ex.bodyString()).get("sessionId");
    }

    /** An in-memory {@link ServerExchange} with settable request headers and a captured response. */
    private static final class FakeExchange implements ServerExchange {
        private final String method;
        private final String path;
        private final byte[] body;
        private final Map<String, String> requestHeaders = new HashMap<>();
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        int status = -1;

        FakeExchange(String method, String path, String body) {
            this.method = method;
            this.path = path;
            this.body = body.getBytes(StandardCharsets.UTF_8);
        }

        FakeExchange header(String name, String value) {
            requestHeaders.put(name, value);
            return this;
        }

        @Override public String method() { return method; }
        @Override public String path() { return path; }
        @Override public String rawQuery() { return null; }
        @Override public String requestHeader(String name) { return requestHeaders.get(name); }
        @Override public String remoteAddress() { return "127.0.0.1"; }
        @Override public InputStream requestBody() { return new ByteArrayInputStream(body); }
        @Override public void setResponseHeader(String name, String value) { /* ignored */ }

        @Override
        public OutputStream beginResponse(int status, long length) {
            this.status = status;
            return out;
        }

        @Override public void close() { }

        String bodyString() { return out.toString(StandardCharsets.UTF_8); }
    }
}
