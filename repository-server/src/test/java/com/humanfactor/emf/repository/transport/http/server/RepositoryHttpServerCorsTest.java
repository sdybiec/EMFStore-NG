package com.humanfactor.emf.repository.transport.http.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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

    /**
     * <b>Every response header a browser client reads off an error is in the expose list.</b>
     *
     * <h2>Why a second test rather than another line in the one above</h2>
     *
     * That test spot-checks {@code X-Quota-Scope} as the representative, which is how the residency trio came
     * to be added to the list with nothing asserting them: a spot-check passes for the header it names and
     * says nothing about the five beside it. The list is the browser's whole access to these — a header the
     * server sends and does not expose is a header JS cannot read, so an unexposed one is identical to an
     * unsent one from the client's side, and silently so.
     *
     * <p>The names are written out here and that is a hand-maintained list, which this repository distrusts
     * for good reason. The derived version needs the set of response headers {@code RepositoryHttpClient} and
     * {@code transport.ts} read on a refusal, and those live in two other modules — one of them not even on
     * this module's classpath. Named as a lead in the ledger rather than built badly here; until then this
     * test fails when someone adds a mapping and forgets the list, which is the drift that actually happened.
     */
    @Test
    void everyErrorHeaderAClientReadsIsExposedToBrowsers() throws Exception {
        CorsExchange ex = new CorsExchange("GET", "/metrics").origin(APP);
        server(APP).handle(ex);

        String exposed = ex.responseHeaders.get("Access-Control-Expose-Headers");
        for (String header : new String[] {
                "X-Quota-Scope",                     // 402: which budget
                "X-Vellum-Conflict",                 // 409: which outcome
                "X-Vellum-Unavailable",              // 503: leave or wait
                "X-Vellum-Residency-Tenant",         // 451: whose data
                "X-Vellum-Residency-Pinned-Region",  // 451: where to retry
                "X-Vellum-Residency-Node-Region",    // 451: who refused
                "X-Correlation-Id",
                "Retry-After"}) {
            assertTrue(exposed.contains(header),
                    "a browser cannot read " + header + ", which the server sends and both clients map. An "
                            + "unexposed header is indistinguishable from an unsent one on the JS side, so the "
                            + "typed error it feeds degrades to a message. Exposed: " + exposed);
        }
    }

    /**
     * <b>Every response echoes the correlation id the request is logged under, which nothing used to send.</b>
     *
     * <h2>Advertised before it was sent</h2>
     *
     * {@code X-Correlation-Id} is in the expose list above so a browser may read it, {@code correlationId} is a
     * documented field of every JS error, and {@code transport.test.ts} asserts that field — against a
     * {@code mockFetch} that supplies the header. So the client half was tested with a fixture that provided
     * what no server produced, and every real error carried {@code correlationId: undefined}. Three places
     * claimed the header existed on responses; no code path set one.
     *
     * <h2>Two cases, and the second is the one worth having</h2>
     *
     * Echoing a caller's own id is the easy half. <b>Minting one when the caller sent none</b> is the half that
     * pays: the request-scope has always generated an id for the logs in that case, and until now the caller
     * had no way to learn it. A failure an operator can grep for is the whole point of the header.
     *
     * <p>Not CORS-dependent, and deliberately asserted with no {@code Origin} on the request: this is set at
     * the request edge for every response, so a same-origin desktop client gets it too. A test that sent an
     * Origin would pass equally if the header were emitted only inside the CORS branch.
     */
    @Test
    void everyResponseCarriesTheCorrelationIdItWasLoggedUnder() throws Exception {
        CorsExchange echoed = new CorsExchange("GET", "/metrics");
        echoed.requestHeaders.put("X-Correlation-Id", "caller-supplied-id");
        server().handle(echoed);
        assertEquals("caller-supplied-id", echoed.responseHeaders.get("X-Correlation-Id"),
                "the caller's own correlation id did not come back, so a client cannot confirm the server "
                        + "logged the request under the id it sent");

        CorsExchange minted = new CorsExchange("GET", "/metrics");
        server().handle(minted);
        String id = minted.responseHeaders.get("X-Correlation-Id");
        assertNotNull(id,
                "a request that carried no correlation id got no id back, and the server minted one for its "
                        + "own logs regardless -- so the one line an operator would grep for is a value the "
                        + "caller was never told. This is the case the header exists for");
        assertTrue(id.length() > 8 && !id.equals("caller-supplied-id"),
                "the minted id is not a fresh value: " + id);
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
        final Map<String, String> requestHeaders = new HashMap<>();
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
