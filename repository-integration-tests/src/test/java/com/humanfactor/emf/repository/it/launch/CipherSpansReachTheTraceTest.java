package com.humanfactor.emf.repository.it.launch;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>An encrypting node's cipher work shows up in the trace, which it did not.</b>
 *
 * <h2>The defect</h2>
 *
 * {@code EncryptingVersionCodec.withTracer} carries a precise claim in its own javadoc: attach a tracer "so
 * the seal/open cipher work shows as {@code cipher.seal}/{@code cipher.open} spans nested under the commit or
 * checkout that drove it — making cipher latency visible in a trace" (PROD-07). It had <b>no caller outside
 * its own unit test</b>. The launcher builds a {@code SamplingTracer} and hands it to the repository service
 * one line away; the codec, built ~100 lines earlier, got {@code Tracer.NOOP} and kept it. So on an encrypting
 * node a commit's trace showed the commit and <em>not</em> the seal inside it — which is where the time goes
 * on a large version, and the single reason someone would turn tracing on while chasing commit latency.
 *
 * <p>Found by {@code CompositionSetterReachabilityTest}, not by reading: the class-level reachability tier
 * passes this class (the launcher constructs it on every encrypting launch), and the defect was one method
 * down.
 *
 * <h2>Why this test exists as well as that one</h2>
 *
 * <b>The guard proves the call site exists; it cannot prove a span is emitted.</b> That is written in the
 * guard's own "what this does not decide" — a setter wired with a value that cannot matter satisfies it
 * exactly as a real wire does, and {@code withTracer(Tracer.NOOP)} would be precisely that. Nothing in the
 * tree asserted the span names at all before this test: {@code cipher.seal} and {@code cipher.open} appeared
 * only in production source.
 *
 * <p>So this drives a real encrypted commit through a launched node and reads the <b>live scrape</b>. The
 * spans reach {@code /metrics} as {@code vellum_operation_duration_seconds} with an {@code operation} label,
 * which makes "was the cipher traced" a question the shipped observability surface answers about itself.
 *
 * <h2>The control, and why presence alone would be worthless here</h2>
 *
 * A node with encryption <em>off</em> must show no cipher series. Without that, the assertion is satisfied by
 * a scrape that names {@code cipher.seal} for any reason — including a histogram pre-registered at boot with
 * no observations, which is exactly what a correctly-wired quiet server and a completely unwired one both
 * render. {@code PerformanceMetricsWiringTest} states this rule for the §13.3 slice and it applies verbatim
 * one surface over.
 */
class CipherSpansReachTheTraceTest {

    private static final String MASTER = "test-master-secret-do-not-reuse";
    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");
    private static final ModelElementId BOOK = ModelElementId.fromString("b0");

    @Test
    void aCommitOnAnEncryptingNodeTracesTheSealItPerformed() throws Exception {
        String url = h2();
        JdbcDataSource ds = datasource(url);
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of(
                "VELLUM_KEYRING_MASTER", MASTER,
                "VELLUM_ENCRYPTION_AT_REST", "true",
                "VELLUM_TENANTS", "acme",
                "VELLUM_GOVERNANCE_PROJECT_TENANTS", "acmeDocs=acme",
                // Every trace sampled: at the default of 0 the sampler drops them and the histogram stays
                // empty on a correctly wired node, so this test would fail for a reason that is not the wire.
                "VELLUM_TRACING_SAMPLE_RATE", "1")), ds)) {

            RepositoryHttpClient client = client(node);
            VersionId base = seed(client, "acmeDocs");
            client.commit("acmeDocs", Branch.DEFAULT, base, retitle("Dune"), LOG);

            String scrape = scrape(node);
            assertTrue(scrape.contains("operation=\"cipher.seal\""),
                    "a commit on a node with encryption at rest produced no cipher.seal span. "
                            + "EncryptingVersionCodec.withTracer is wired by nobody, so the codec keeps "
                            + "Tracer.NOOP while the service beside it gets the real tracer -- the seal is "
                            + "invisible in the trace of the commit that performed it. Scrape was:\n" + scrape);
            assertTrue(scrape.contains("operation=\"commit\""),
                    "the commit itself was not traced either, so the assertion above is not about the codec "
                            + "specifically -- the sampler or the tracer wiring is off and this test says "
                            + "nothing about cipher spans");
        }
    }

    /**
     * The control. With encryption off there is no cipher work to trace, so the series must be absent — which
     * is what makes the assertion above a statement about the seal and not about the string appearing in a
     * scrape for some other reason.
     */
    @Test
    void aNodeWithoutEncryptionAtRestTracesNoCipherWork() throws Exception {
        String url = h2();
        JdbcDataSource ds = datasource(url);
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of(
                "VELLUM_TRACING_SAMPLE_RATE", "1")), ds)) {

            RepositoryHttpClient client = client(node);
            VersionId base = seed(client, "plainDocs");
            client.commit("plainDocs", Branch.DEFAULT, base, retitle("Dune"), LOG);

            String scrape = scrape(node);
            assertTrue(scrape.contains("operation=\"commit\""),
                    "the commit was not traced, so this control cannot distinguish \"no cipher spans\" from "
                            + "\"no spans at all\" and proves nothing about the cipher");
            assertEquals(false, scrape.contains("cipher."),
                    "a node with no encryption at rest reported cipher spans, so the positive assertion is "
                            + "not about the seal: something names these series whatever the codec does");
        }
    }

    // ---- fixture ---------------------------------------------------------------------------------------------

    private static String h2() {
        return "jdbc:h2:mem:cipherspans" + UUID.randomUUID().toString().replace("-", "")
                + ";DB_CLOSE_DELAY=-1";
    }

    private static ServerLauncher.Config config(String jdbcUrl, Map<String, String> extra) {
        Map<String, String> env = new LinkedHashMap<>(Map.of(
                "VELLUM_REPOSITORY_PORT", "0",
                "VELLUM_ADMIN_PORT", "0",
                "VELLUM_USERS", "admin:secret",
                "VELLUM_OPERATORS", "admin",
                "VELLUM_DB_URL", jdbcUrl));
        env.putAll(extra);
        return ServerLauncher.Config.fromEnvironment(env);
    }

    private static JdbcDataSource datasource(String url) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(url);
        return ds;
    }

    private static RepositoryHttpClient client(ServerLauncher.Node node) {
        RepositoryHttpClient c = new RepositoryHttpClient(
                URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
        c.login("admin", "secret");
        return c;
    }

    private static String scrape(ServerLauncher.Node node) throws Exception {
        HttpResponse<String> resp = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create(
                        "http://localhost:" + node.repositoryPort() + "/metrics")).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(200, resp.statusCode(), "the /metrics scrape did not answer 200");
        return resp.body();
    }

    private static VersionId seed(RepositoryHttpClient c, String projectId) {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(BOOK, "Book"));
        return c.share(projectId, project, LOG);
    }

    private static ChangePackage retitle(String title) {
        return new ChangePackage(List.of(new AttributeOperation(BOOK, "title", null, title)), LOG);
    }
}
