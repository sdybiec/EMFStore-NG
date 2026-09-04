package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.transport.hessian.client.VellumHessianClient;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * A node's request counters count the node's requests, including the ones that arrive over Hessian.
 *
 * <h2>What this was</h2>
 * {@code RequestCounters} lived in the server tier and was owned by {@code RepositoryHttpServer}, so
 * {@code vellum_http_requests_total} counted the two JSON ports and nothing else. Every call over the optional
 * Hessian port was missing from the node's request rate, and every Hessian {@code 429} was missing from
 * {@code vellum_http_rate_limited_total} — <b>while spending the same shared limiter's budget</b>, so the
 * refusals were real and invisible at the same time.
 *
 * <p>Nothing malfunctioned, which is the recurring difficulty with this class of gap: an operator reading the
 * node's request rate was reading a fraction of it, with nothing to say which fraction. It is the same argument
 * as the correlation-id gap on this port — a signal that costs nothing until someone is trying to explain an
 * incident with it.
 *
 * <p>The counter now lives in {@code protocol} beside the rate limiter and the load shedder, for the reason those
 * are there: <b>a node has one request rate, not one per port.</b> One instance is built by the launcher and
 * handed to both transports.
 *
 * <h2>The asymmetry this file used to defend</h2>
 * It said {@code vellum_http_errors_total} counts requests answered with an error <em>status</em>, that a Hessian
 * fault travels inside a {@code 200} and so is not one, and that such a call is visible anyway in "the audit trail
 * and the domain metrics, which sit below the transport and have always covered it."
 *
 * <p><b>The compensating claim was false in both halves.</b> The audit log records admin actions and login
 * outcomes — not a denied read or a conflicting commit on the repository path. The operation-error metric is fed
 * from {@code Span.recordError}, and {@code SamplingTracer} returns {@code Span.NOOP} whenever
 * {@code vellum.tracing.sample-rate} is {@code 0}, which is the default; only {@code commit} records on its span
 * even when it is not. So on a default node a refused Hessian call was recorded nowhere.
 *
 * <p>Nor was it definitional. {@code RepositoryHttpServer} bumps the counter for every {@code RuntimeException}
 * it catches, whatever status follows, so the metric already meant "a request that failed" on two ports. The
 * servlet now counts the third, and {@link #aHessianCallThatFailsServerSideIsCountedAsAnError()} pins it.
 *
 * <p>Recorded at length because of how it was found: not by a failing test — nothing failed — but by being asked
 * to <em>verify</em> a justification, and discovering it could not be, which is the third time in this sequence
 * that prose arguing a gap closed turned out to be the gap.
 *
 * <p>The HTTP-level refusals this port does issue (429, 503, 501, 401, 403, 404, 405) are counted. That sentence
 * used to end there, with {@link #aHessianRefusalIsCountedAsAnErrorStatus()} pinning one of the seven — an
 * enumeration in a comment standing in for six checks that did not exist. {@code HessianRefusalStatusesTest} now
 * covers the three nothing reached (501 on both servlets, 400, and the checkout route's 405, which turned out to
 * be counted nowhere at all); 429, 503, 401, 403 and 404 are pinned by the edge-control and authorization suites.
 */
class HessianPortCountersTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");
    private static final Pattern COUNTER = Pattern.compile("^(\\S+) (\\d+)$", Pattern.MULTILINE);

    /** The traced-commit count on the node's /metrics, labelled as the exporter renders it. */
    private static final String COMMIT_SPANS = "vellum_operation_duration_seconds_count{operation=\"commit\"}";

    @Test
    void aCallOverHessianAppearsInTheNodesRequestTotal() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(node(null))) {
            String session = seedAndLogin(node);
            long before = counter(node, "vellum_http_requests_total");

            VellumHessianClient vellum = hessian(node, session);
            assertEquals(1, vellum.projects().listProjects().size());
            vellum.sync().headOf("lib", Branch.DEFAULT);

            long after = counter(node, "vellum_http_requests_total");
            assertTrue(after - before >= 2,
                    "two calls crossed the Hessian port and the node's request total moved by " + (after - before)
                            + ". A port whose traffic is missing from the node's request rate is a port an "
                            + "operator cannot see, and the rate they can see is wrong rather than partial.");
        }
    }

    /**
     * ...and so does a checkout, which is served by a different servlet.
     *
     * <p>The counters are not applied at the port, they are applied per servlet, so "the Hessian port is counted"
     * is two claims. The one proved above is the RPC servlet's. This route is the one whose omission would matter
     * most to the number an operator reads: a checkout streams a whole project, so it is the most expensive
     * request the port serves and the one whose absence most distorts what the node looks like it is doing.
     */
    @Test
    void aCheckoutOverTheStreamRouteIsCountedToo() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(node(null))) {
            String session = seedAndLogin(node);
            long before = counter(node, "vellum_http_requests_total"); // the scrape itself is not counted

            assertEquals("Book", hessian(node, session).checkout("lib").project()
                    .element(ModelElementId.fromString("b0")).type());

            assertEquals(1, counter(node, "vellum_http_requests_total") - before,
                    "a checkout crossed the Hessian port's stream route and the node's request total did not "
                            + "move, so the largest request this node serves is the one missing from its rate");
        }
    }

    /**
     * A call that reaches the endpoint and fails is counted, though it comes back inside a {@code 200}.
     *
     * <p>An access denial rather than a conflict, deliberately: it is the failure that produces <em>nothing</em>
     * anywhere else. A conflicting commit at least records on its span when trace sampling is on; a caller
     * refused by the ACL over this port wrote to no audit log, no domain metric and no counter, on a default node,
     * ever. That is what "a request that failed" has to include for the number to mean the same thing on all three
     * ports.
     */
    @Test
    void aHessianCallThatFailsServerSideIsCountedAsAnError() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(node(null))) {
            seedAndLogin(node); // admin shares "lib" and is the only principal granted on it
            RepositoryHttpClient json = new RepositoryHttpClient(
                    URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
            String mallory = json.login("mallory", "pw");
            long before = counter(node, "vellum_http_errors_total");

            assertThrows(RuntimeException.class,
                    () -> hessian(node, mallory).sync().headOf("lib", Branch.DEFAULT),
                    "a caller with no grant must be refused");

            assertEquals(1, counter(node, "vellum_http_errors_total") - before,
                    "the Hessian port refused a call inside a 200 and the node's error total did not move. The "
                            + "JSON port counts the identical refusal, so the metric would mean two things.");
        }
    }

    /**
     * A commit taken over Hessian appears in the node's operation-latency histogram.
     *
     * <p>The claim left standing after the error counter was fixed, and the reason the fix was needed: the
     * argument for not counting a Hessian fault was that such a call is visible below the transport instead,
     * "in the domain metrics". Half of why that failed is that {@code SamplingTracer} drops every span when
     * {@code vellum.tracing.sample-rate} is {@code 0}. The other half was never in doubt but was never checked —
     * that with sampling <em>on</em>, the tracer is attached low enough to see this port at all.
     *
     * <p>It is a wiring claim of exactly the shape that has failed twice here already. The launcher calls
     * {@code withTracer} on {@code repositoryService}, below {@code SecuredRepositoryService} and below both
     * transports; move it up to the JSON server, or attach it to the guarded service the JSON ports are handed,
     * and every Hessian call silently vanishes from the node's latency and error histograms while every test
     * stays green. Sampling is forced to 1 here because the default of 0 would make this pass by measuring
     * nothing on a node that had no tracer at all.
     */
    @Test
    void aCommitOverHessianReachesTheNodesOperationMetrics() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(tracingNode())) {
            String session = seedAndLogin(node);
            VellumHessianClient vellum = hessian(node, session);
            VersionId base = vellum.sync().headOf("lib", Branch.DEFAULT);
            long before = counter(node, COMMIT_SPANS);

            vellum.sync().commit("lib", Branch.DEFAULT, base, edit(), LOG, "admin");

            assertEquals(1, counter(node, COMMIT_SPANS) - before,
                    "a commit crossed the Hessian port and the node's traced commit count did not move, so the "
                            + "tracer sits above this transport and the port's latency is invisible");
        }
    }

    /**
     * A Hessian refusal lands in the error total.
     *
     * <p>{@code /rpc} answers a {@code GET} with {@code 405}: the cheapest HTTP-level refusal this port issues,
     * and enough to show the error counter is fed from here too rather than only the request counter.
     */
    @Test
    void aHessianRefusalIsCountedAsAnErrorStatus() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(node(null))) {
            seedAndLogin(node);
            long before = counter(node, "vellum_http_errors_total");

            HttpResponse<String> refused = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + node.hessianPort() + "/rpc"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(405, refused.statusCode(), "the RPC route should refuse a GET");

            assertEquals(1, counter(node, "vellum_http_errors_total") - before,
                    "the Hessian port refused a request and the node's error total did not move");
        }
    }

    /**
     * A Hessian call throttled by the shared limiter is counted as rate-limited.
     *
     * <p>The sharpest version of the original gap: the limiter instance was already shared, so a Hessian refusal
     * spent the node's budget while appearing in none of its counters. The refusal was real and unobservable.
     */
    @Test
    void aThrottledHessianCallIsCountedAsRateLimited() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(node(3))) {
            String session = seedAndLogin(node); // login + share + the metrics scrape spend from the same budget
            long before = counter(node, "vellum_http_rate_limited_total");

            VellumHessianClient vellum = hessian(node, session);
            assertThrows(RuntimeException.class, () -> {
                for (int i = 0; i < 10; i++) {
                    vellum.sync().headOf("lib", Branch.DEFAULT);
                }
            }, "ten calls against a budget of three should have been throttled");

            assertTrue(counter(node, "vellum_http_rate_limited_total") > before,
                    "a Hessian call was refused by the node's rate limiter and vellum_http_rate_limited_total "
                            + "did not move, so the budget is shared and the accounting is not");
        }
    }

    // ---- helpers -----------------------------------------------------------------------------------------

    /** One counter's value from the JSON port's {@code /metrics}; 0 when the counter is absent. */
    private static long counter(ServerLauncher.Node node, String name) throws Exception {
        HttpResponse<String> scrape = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + node.repositoryPort() + "/metrics"))
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        Matcher m = COUNTER.matcher(scrape.body());
        while (m.find()) {
            if (m.group(1).equals(name)) {
                return Long.parseLong(m.group(2));
            }
        }
        return 0L;
    }

    private static String seedAndLogin(ServerLauncher.Node node) {
        RepositoryHttpClient json = new RepositoryHttpClient(
                URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
        String session = json.login("admin", "admin");
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("b0"), "Book"));
        json.share("lib", project, LOG);
        return session;
    }

    private static VellumHessianClient hessian(ServerLauncher.Node node, String session) {
        return new VellumHessianClient(URI.create("http://localhost:" + node.hessianPort()),
                HttpClient.newHttpClient()).useSession(session);
    }

    /** As {@link #node}, unmetered, but with trace sampling forced on so the operation metrics record anything. */
    private static ServerLauncher.Config tracingNode() {
        ServerLauncher.Config.Tuning tuning = new ServerLauncher.Config.Tuning(
                null, 60_000L, null, "INFO", 1, "jdk", 30_000, // sample every trace
                false, false, "none", List.of(), null, null);
        return new ServerLauncher.Config(0, 0, 0, null, null, null,
                Map.of("admin", "admin", "mallory", "pw"), Set.of("admin"), ServerLauncher.Config.Auth.memory(),
                null, null, 5, 4, null, null, null, null, null, null, 10, tuning);
    }

    /** A one-element change package, enough to make the server take a real commit. */
    private static ChangePackage edit() {
        return new ChangePackage(List.of(new CreateDeleteOperation(
                ModelElement.create(ModelElementId.fromString("b1"), "Book"), false)), LOG);
    }

    private static ServerLauncher.Config node(Integer rateLimitMax) {
        ServerLauncher.Config.Tuning tuning = rateLimitMax == null ? null
                : new ServerLauncher.Config.Tuning(rateLimitMax, 60_000L, null, "INFO", 0, "jdk", 30_000,
                        false, false, "none", List.of(), null, null);
        return new ServerLauncher.Config(0, 0, 0, null, null, null,
                Map.of("admin", "admin", "mallory", "pw"), Set.of("admin"), ServerLauncher.Config.Auth.memory(),
                null, null, 5, 4, null, null, null, null, null, null, 10, tuning);
    }
}
