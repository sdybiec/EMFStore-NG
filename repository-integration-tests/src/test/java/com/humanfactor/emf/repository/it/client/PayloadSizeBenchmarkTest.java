package com.humanfactor.emf.repository.it.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.HttpCompression;
import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * <b>Payload size</b> (spec §14.7): the companion to
 * {@link HighLatencyTransportBenchmarkTest}, which measures the other half of what a bad link charges.
 *
 * <h2>Why this exists</h2>
 * Its sibling ends with "the number of round-trips per operation — <em>not bandwidth</em> — is what to minimize".
 * That was true when nothing here measured bytes, and it is half the story: on a link that is slow as well as
 * distant, a 300 KB checkout costs seconds no round-trip count explains. Nothing asserted a payload size, so
 * nothing would have noticed the port sending ten times more than it needed to — and, once compression went in,
 * nothing would have noticed it silently switching off.
 *
 * <h2>What is measured, and how faithfully</h2>
 * <b>Responses are real wire bytes.</b> They arrive in this test's hand from a real server over a real socket,
 * so what is reported is what crossed it.
 *
 * <p><b>Requests are real bytes of a real accepted request.</b> The body is built here rather than by
 * {@code RepositoryHttpClient}, and then actually sent — a reported upload size is one the server took a 2xx on.
 * What that does <em>not</em> prove is that the shipped client builds the same body, which is a different claim
 * and is asserted separately by {@code GzipOnTheJsonPortTest.aGzippedRequestBodyIsAccepted}. Stated because
 * measuring an imitation of the client and calling it the client is exactly the substitution this repository
 * keeps finding.
 *
 * <h2>What is asserted rather than merely printed</h2>
 * Sizes are a moving target — a wider attribute or a longer id changes every number — so the assertions are the
 * shape rather than the values: compression pays off more as payloads grow, a large payload compresses by at
 * least 4× (measured ~25×, so the floor has room), and a payload below the threshold is not compressed at all.
 * A regression that turns compression off fails {@code GzipOnTheJsonPortTest} in the default build; this is
 * where the magnitude is recorded.
 *
 * <p>Opt-in: {@code mvn -q test -Dtest=PayloadSizeBenchmarkTest -Dvellum.bench=true}. Tunable:
 * {@code -Dvellum.bench.payloadOps} (1,10,100,1000).
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class PayloadSizeBenchmarkTest {

    private static final LogMessage LOG = new LogMessage("bench", Instant.ofEpochSecond(1_700), "payload");

    private final String opsCsv = System.getProperty("vellum.bench.payloadOps", "1,10,100,1000");

    private RepositoryHttpServer server;
    private URI base;
    private String session;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("bench", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        server = new RepositoryHttpServer(
                new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy()), sessions, 0).start();
        base = URI.create("http://localhost:" + server.port());
        RepositoryHttpClient client = new RepositoryHttpClient(base, HttpClient.newHttpClient());
        client.login("bench", "pw");
        session = client.sessionId();
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    private record Sizes(int plain, int gzipped) {
        double ratio() {
            return gzipped == 0 ? 0 : (double) plain / gzipped;
        }
    }

    @Test
    void benchmarkPayloadSize() throws Exception {
        int[] sweep = parse(opsCsv);
        System.out.printf("%n==== payload size on the JSON port (bytes on the wire) ====%n");
        System.out.printf("  %-10s %-26s %-26s%n", "elements", "share upload", "checkout download");
        System.out.printf("  %-10s %-26s %-26s%n", "", "plain / gzip (ratio)", "plain / gzip (ratio)");

        List<Sizes> downloads = new ArrayList<>();
        for (int n : sweep) {
            String projectId = "P" + n;
            Sizes upload = measureShare(projectId, n);
            Sizes download = measureCheckout(projectId);
            downloads.add(download);
            System.out.printf("  %-10d %-26s %-26s%n", n, cell(upload), cell(download));
        }

        // The shape, not the values. A bigger payload must compress relatively better: JSON's redundancy is what
        // gzip eats, and there is more of it in a thousand elements than in one.
        Sizes small = downloads.get(0);
        Sizes large = downloads.get(downloads.size() - 1);
        assertTrue(large.ratio() > small.ratio(),
                "compression must pay off more as payloads grow, not less: " + small + " then " + large);

        // A floor far below what was measured (~25x), so this fails on compression going away rather than on
        // a codec getting slightly wordier.
        if (sweep[sweep.length - 1] >= 100) {
            assertTrue(large.ratio() >= 4.0,
                    "a large checkout compressed by only " + String.format("%.1f", large.ratio())
                            + "x — compression is off, or the payload stopped being JSON-shaped");
        }

        // And the other end: below the threshold nothing is compressed, so the two sizes are the same body.
        Sizes head = measureHead("P" + sweep[0]);
        assertEquals(head.plain(), head.gzipped(),
                "a sub-threshold response must be identical whether or not gzip was offered");
        assertTrue(head.plain() < HttpCompression.MIN_WORTH_COMPRESSING,
                "the head response is meant to be the small case; it measured " + head.plain());
    }

    // ---- the two directions ---------------------------------------------------

    /**
     * A share upload, both ways, as bytes the server accepted.
     *
     * <p>The plain body is measured by sending it plain; the compressed one by gzipping the same bytes and
     * sending that. Both are 2xx or this throws, so neither number is the size of a request that would have been
     * rejected.
     */
    private Sizes measureShare(String projectId, int elements) throws Exception {
        byte[] json = Json.write(Json.obj(
                "initial", WireCodec.encodeProject(project(elements)),
                "log", WireCodec.encodeLog(LOG))).getBytes(StandardCharsets.UTF_8);
        byte[] gzipped = HttpCompression.deflate(json);

        accepted(post(projectId + "-plain", json, false));
        accepted(post(projectId, gzipped, true));
        return new Sizes(json.length, gzipped.length);
    }

    /** A checkout download, both ways, as bytes that crossed the socket. */
    private Sizes measureCheckout(String projectId) throws Exception {
        return new Sizes(get("/projects/" + projectId + "/checkout?branch=" + Branch.DEFAULT, false).length,
                get("/projects/" + projectId + "/checkout?branch=" + Branch.DEFAULT, true).length);
    }

    /** The smallest thing the port says — one version id. */
    private Sizes measureHead(String projectId) throws Exception {
        return new Sizes(get("/projects/" + projectId + "/head?branch=" + Branch.DEFAULT, false).length,
                get("/projects/" + projectId + "/head?branch=" + Branch.DEFAULT, true).length);
    }

    // ---- plumbing -------------------------------------------------------------

    private HttpResponse<byte[]> post(String projectId, byte[] body, boolean gzip) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(base.resolve("/projects/" + projectId + "/share"))
                .header("X-Session-Id", session)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (gzip) {
            builder.header("Content-Encoding", HttpCompression.GZIP);
        }
        return HttpClient.newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private byte[] get(String pathAndQuery, boolean gzip) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(base.resolve(pathAndQuery))
                .header("X-Session-Id", session).GET();
        if (gzip) {
            builder.header("Accept-Encoding", HttpCompression.GZIP);
        }
        HttpResponse<byte[]> response =
                HttpClient.newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
        accepted(response);
        return response.body();
    }

    private static void accepted(HttpResponse<byte[]> response) {
        assertEquals(2, response.statusCode() / 100,
                "a measured payload must be one the server accepted; got " + response.statusCode() + " "
                        + new String(response.body(), StandardCharsets.UTF_8));
    }

    private static InMemoryProject project(int elements) {
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < elements; i++) {
            ModelElement e = ModelElement.create(ModelElementId.fromString("e-" + i), "Book");
            e.setAttribute("title", "The Title Of Book Number " + i);
            project.addElement(e);
        }
        return project;
    }

    private static String cell(Sizes s) {
        return String.format("%,d / %,d (%.1fx)", s.plain(), s.gzipped(), s.ratio());
    }

    private static int[] parse(String csv) {
        String[] parts = csv.split(",");
        int[] values = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            values[i] = Integer.parseInt(parts[i].trim());
        }
        return values;
    }
}
