package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.admin.health.ServerMetrics;
import com.humanfactor.emf.repository.protocol.RateLimiter;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.transport.Tls;

import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code /metrics} scrape endpoint (spec §13.3): a monitoring system reads Prometheus-format
 * metrics over HTTPS — request counters plus repository gauges — and the endpoint itself is
 * unauthenticated, uncounted, and exempt from the edge rate limiter.
 */
class MetricsEndpointTest {

    private SSLContext tls;
    private SessionManager sessions;
    private SecuredRepositoryService secured;
    private RepositoryHttpServer server;
    private URI baseUri;

    @BeforeEach
    void setUp() throws Exception {
        tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        sessions = new SessionManager(users);
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    private void start(RateLimiter limiter) {
        Map<String, Integer> byProject = new LinkedHashMap<>();
        byProject.put("p1", 3);
        byProject.put("p2", 4);
        ServerMetrics snapshot = new ServerMetrics(2, 7, byProject);

        RepositoryHttpServer s = new RepositoryHttpServer(secured, sessions, 0, tls)
                .withMetrics(() -> snapshot);
        if (limiter != null) {
            s.withRateLimiter(limiter);
        }
        server = s.start();
        baseUri = URI.create("https://localhost:" + server.port());
    }

    private HttpResponse<String> scrape() throws Exception {
        return HttpClient.newBuilder().sslContext(tls).build().send(
                HttpRequest.newBuilder(URI.create(baseUri + "/metrics")).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    @Test
    void scrapeExposesRequestCountersAndRepositoryGauges() throws Exception {
        start(null);
        RepositoryHttpClient client = RepositoryHttpClient.https(baseUri, tls);
        client.login("alice", "pw");                                   // 1 request, success
        assertThrows(RuntimeException.class,
                () -> client.headOf("nonexistent", Branch.DEFAULT));    // 1 request, error

        HttpResponse<String> resp = scrape();
        assertEquals(200, resp.statusCode());
        assertTrue(resp.headers().firstValue("Content-Type").orElse("").startsWith("text/plain"));

        String body = resp.body();
        assertTrue(body.contains("vellum_http_requests_total 2"), body); // the scrape itself is not counted
        assertTrue(body.contains("vellum_http_errors_total 1"), body);
        assertTrue(body.contains("vellum_projects 2"), body);
        assertTrue(body.contains("vellum_versions_total 7"), body);
        assertTrue(body.contains("vellum_versions{project=\"p1\"} 3"), body);
    }

    @Test
    void scrapeIsExemptFromRateLimiting() throws Exception {
        start(new RateLimiter(1, 60_000)); // a very tight limit
        // Repeated scrapes all succeed — /metrics bypasses the edge limiter.
        assertEquals(200, scrape().statusCode());
        assertEquals(200, scrape().statusCode());
        assertEquals(200, scrape().statusCode());
    }
}
