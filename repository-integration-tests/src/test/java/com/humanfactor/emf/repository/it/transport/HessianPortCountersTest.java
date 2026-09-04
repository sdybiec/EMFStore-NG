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

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.transport.hessian.client.VellumHessianClient;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;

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
 * <h2>The one asymmetry, and why it is correct</h2>
 * {@code vellum_http_errors_total} counts requests answered with an error <em>status</em>. A Hessian call that
 * fails server-side comes back as a fault inside a {@code 200}, so it is not one, and is not counted. That is
 * the metric's own definition rather than a shortfall in the wiring — the place a refused Hessian call shows up
 * is the audit trail and the domain metrics, which sit below the transport and have always covered it.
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

    private static ServerLauncher.Config node(Integer rateLimitMax) {
        ServerLauncher.Config.Tuning tuning = rateLimitMax == null ? null
                : new ServerLauncher.Config.Tuning(rateLimitMax, 60_000L, null, "INFO", 0, "jdk", 30_000,
                        false, false, "none", List.of(), null, null);
        return new ServerLauncher.Config(0, 0, 0, null, null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(),
                null, null, 5, 4, null, null, null, null, null, null, 10, tuning);
    }
}
