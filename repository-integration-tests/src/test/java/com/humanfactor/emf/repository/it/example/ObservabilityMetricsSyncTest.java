package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.admin.health.ServerMetrics;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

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
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's observability story (spec §13.3): an operator monitors a running Vellum server by scraping
 * its {@code /metrics} endpoint, which renders <b>Prometheus</b>-format metrics — HTTP request counters at
 * the transport edge plus live repository gauges (project and version counts). A colleague does some work
 * over the wire (login, share the library, two commits, and one failing request); the operator then scrapes
 * {@code /metrics} and reads the numbers back.
 *
 * <p>The gauges are fed live from the {@link VersioningEngine}, so they reflect the very commits just made;
 * the counters are incremented at the request edge, and the {@code /metrics} scrape is itself unauthenticated
 * and <em>uncounted</em>, so monitoring never perturbs the numbers it reports.
 */
class ObservabilityMetricsSyncTest {

    private final ModelElementId book = ModelElementId.fromString("b0");

    private SSLContext tls;
    private VersioningEngine engine;
    private RepositoryHttpServer server;
    private URI baseUri;

    @BeforeEach
    void startMonitoredServer() throws Exception {
        tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        engine = new VersioningEngine(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(engine), sessions, new AclAuthorizationStrategy());
        // Feed the /metrics endpoint live repository gauges from the engine.
        server = new RepositoryHttpServer(secured, sessions, 0, tls).withMetrics(this::liveMetrics).start();
        baseUri = URI.create("https://localhost:" + server.port());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void anOperatorScrapesLiveRepositoryMetrics() throws Exception {
        // A colleague works over the wire: login, share the library, two commits — and one failing request.
        RepositoryHttpClient client = RepositoryHttpClient.https(baseUri, tls);
        client.login("alice", "pw");                                             // request 1
        VersionId base = client.share("gutenberg", library(), log("share the library")); // request 2 (v0)
        VersionId v1 = client.commit("gutenberg", Branch.DEFAULT, base,
                retitle("Grimms' Fairy Tales (annotated)"), log("annotate b0"));  // request 3 (v1)
        client.commit("gutenberg", Branch.DEFAULT, v1,
                retitle("Grimms' Fairy Tales (2nd ed.)"), log("second edition")); // request 4 (v2)
        assertThrows(RuntimeException.class,
                () -> client.headOf("no-such-project", Branch.DEFAULT));           // request 5 (error)

        String metrics = scrape();

        // It is real Prometheus exposition — HELP/TYPE headers for each family.
        assertTrue(metrics.contains("# TYPE vellum_http_requests_total counter"), metrics);
        assertTrue(metrics.contains("# TYPE vellum_projects gauge"), metrics);

        // Request counters at the edge — five requests, one of them an error; the scrape itself is uncounted.
        assertTrue(metrics.contains("vellum_http_requests_total 5"), metrics);
        assertTrue(metrics.contains("vellum_http_errors_total 1"), metrics);

        // Live repository gauges — one project, three versions (v0 + v1 + v2), all under gutenberg.
        assertTrue(metrics.contains("vellum_projects 1"), metrics);
        assertTrue(metrics.contains("vellum_versions_total 3"), metrics);
        assertTrue(metrics.contains("vellum_versions{project=\"gutenberg\"} 3"), metrics);

        // Scraping again does not move the request counter — monitoring never perturbs what it measures.
        scrape();
        assertTrue(scrape().contains("vellum_http_requests_total 5"));
    }

    // ---- helpers ---------------------------------------------------------------

    /** A point-in-time snapshot built from the live engine — the same shape {@code AdminService.metrics} exposes. */
    private ServerMetrics liveMetrics() {
        Map<String, Integer> byProject = new LinkedHashMap<>();
        int total = 0;
        for (String projectId : engine.projects()) {
            int count = engine.versionCount(projectId);
            byProject.put(projectId, count);
            total += count;
        }
        return new ServerMetrics(byProject.size(), total, byProject);
    }

    private String scrape() throws Exception {
        HttpResponse<String> resp = HttpClient.newBuilder().sslContext(tls).build().send(
                HttpRequest.newBuilder(URI.create(baseUri + "/metrics")).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(200, resp.statusCode());
        assertTrue(resp.headers().firstValue("Content-Type").orElse("").startsWith("text/plain"), "content-type");
        return resp.body();
    }

    private InMemoryProject library() {
        InMemoryProject project = new InMemoryProject();
        ModelElement b0 = ModelElement.create(book, "Book");
        b0.setAttribute("title", "Grimms' Fairy Tales");
        project.addElement(b0);
        return project;
    }

    private ChangePackage retitle(String title) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", null, title)), log("retitle"));
    }

    private LogMessage log(String message) {
        return new LogMessage("alice", Instant.ofEpochSecond(1_700), message);
    }
}
