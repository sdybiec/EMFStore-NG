package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.transport.TransportException;
import com.humanfactor.emf.repository.transport.hessian.HessianPaths;
import com.humanfactor.emf.repository.transport.hessian.client.HessianRpcClient;
import com.humanfactor.emf.repository.transport.hessian.client.SnapshotStreamClient;
import com.humanfactor.emf.repository.transport.hessian.client.VellumHessianClient;
import com.humanfactor.emf.repository.transport.http.client.AdminHttpClient;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * The Hessian port observes the node's drain state and its rate limit — the two edge controls that lived only in
 * {@code RepositoryHttpServer} and so applied to only two of the node's three ports.
 *
 * <p>Neither was a hole anyone had opened deliberately. The drain gate matched a route table
 * ({@code POST /projects/…/share|commit}), which made it exactly as complete as that table, and a port that
 * appends versions without going near it simply was not covered: a node pulled from rotation went on accepting
 * commits over Hessian, which is precisely the traffic draining exists to stop. The rate limiter had no second
 * call site at all.
 *
 * <p>The fixes are in different places on purpose, and the tests say which. Drain gating needs nothing from the
 * request, so it moved <em>below</em> the transports onto {@code SecuredRepositoryService}, where a transport
 * cannot fail to have it — including one not written yet. Rate limiting needs the caller's address and must
 * refuse before doing the work, so it stays at the edge and is handed to the binding through the SPI as an
 * {@code EmbeddedServerPolicy}: still transport-applied, no longer transport-optional.
 */
class HessianPortEdgeControlsTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");

    /**
     * Draining refuses new versions on the Hessian port too. Paired both ways: the same client committed happily
     * a moment earlier, and reads keep working after the drain — so this is the drain gate and not a port that
     * broke, and not a gate that swallowed read traffic with it.
     */
    @Test
    void aDrainingNodeRefusesCommitsOverHessianAndStillServesReads() {
        try (ServerLauncher.Node node = ServerLauncher.launch(node(null))) {
            VersionId v0 = seed(node);
            String session = login(node, "admin", "admin");
            HessianRpcClient hessian = rpc(node).useSession(session);

            Version v1 = hessian.commit("lib", Branch.DEFAULT, v0, book("x9"), LOG, "admin");
            assertNotEquals(v0, v1.id(), "commits land while the node is in rotation");

            AdminHttpClient admin = admin(node);
            admin.login("admin", "admin");
            admin.drainNode();

            RuntimeException refused = assertThrows(RuntimeException.class,
                    () -> hessian.commit("lib", Branch.DEFAULT, v1.id(), book("y9"), LOG, "admin"),
                    "a draining node must refuse a new version over Hessian");
            assertTrue(String.valueOf(refused.getMessage()).contains("draining"),
                    "expected a drain refusal, got: " + refused);

            assertEquals(v1.id(), hessian.headOf("lib", Branch.DEFAULT),
                    "draining stops new versions, not reads — in-flight clients must still be able to catch up");
        }
    }

    /**
     * A draining node refuses an imported history too — the call that lands the most versions of any.
     *
     * <p>{@code importHistory} was gated on no port. The JSON route table names share/commit/commit-stream, the
     * guarded service named share and commit, and this sat one line from {@code share} differing by exactly the
     * missing line. It re-materialises an entire version graph, so of everything PROD-04 exists to stop, this is
     * the largest single instance of it.
     *
     * <p>Paired with an export, which must keep working: draining stops new versions, not reads, and a gate that
     * took the read path with it would be the failure it is supposed to prevent.
     */
    @Test
    void aDrainingNodeRefusesAnImportedHistoryAndStillExportsOne() {
        try (ServerLauncher.Node node = ServerLauncher.launch(node(null))) {
            seed(node);
            String session = login(node, "admin", "admin");
            VellumHessianClient vellum = new VellumHessianClient(
                    URI.create("http://localhost:" + node.hessianPort()), HttpClient.newHttpClient())
                    .useSession(session);

            byte[] bundle = vellum.projects().exportHistory("lib");
            vellum.projects().importHistory("lib-copy", bundle); // lands while the node is in rotation

            AdminHttpClient admin = admin(node);
            admin.login("admin", "admin");
            admin.drainNode();

            RuntimeException refused = assertThrows(RuntimeException.class,
                    () -> vellum.projects().importHistory("lib-drained", bundle),
                    "a draining node must refuse an imported history, which is a whole version graph");
            assertTrue(String.valueOf(refused.getMessage()).contains("draining"),
                    "expected a drain refusal, got: " + refused);

            assertNotNull(vellum.projects().exportHistory("lib"),
                    "draining stops new versions, not reads — exporting must still work");
        }
    }

    /**
     * The limit is <em>shared</em>, not merely present on both ports. Budgets are keyed per caller, so one
     * session gets one allowance however it spreads its traffic — and a second, port-local limiter would quietly
     * hand the same client a second allowance.
     *
     * <p>The arithmetic is what carries that, so it is spelled out. A window of two, and the session spends its
     * first token on the <b>JSON</b> port before touching Hessian: the first Hessian call takes the second token
     * and must succeed, the next must be refused. Were the ports metered separately the Hessian port would open
     * with a fresh budget of two and that refusal would never come — so the refusal is the sharing evidence, and
     * the success before it is what keeps this from passing on a merely broken port.
     *
     * <p>Note {@code login} is unauthenticated and keys on the client address, not the session, so it spends
     * from a different bucket and is deliberately not counted here.
     */
    @Test
    void theHessianPortSharesTheRepositoryPortsRateLimitBudget() {
        try (ServerLauncher.Node node = ServerLauncher.launch(node(2))) {
            VersionId v0 = seed(node);
            String session = login(node, "admin", "admin");

            assertEquals(v0, json(node).useSession(session).headOf("lib", Branch.DEFAULT)); // token 1, on JSON

            HessianRpcClient hessian = rpc(node).useSession(session);
            assertEquals(v0, hessian.headOf("lib", Branch.DEFAULT), "token 2, on Hessian");

            RuntimeException throttled = assertThrows(RuntimeException.class,
                    () -> hessian.headOf("lib", Branch.DEFAULT),
                    "the shared limiter must refuse a third call on the Hessian port");
            assertTrue(String.valueOf(throttled.getMessage()).contains("429"),
                    "expected a 429 from the shared limiter, got: " + throttled);
        }
    }

    /** The checkout route is metered too — the largest response the port serves is not the one to exempt. */
    @Test
    void theCheckoutRouteIsMeteredAsWell() {
        try (ServerLauncher.Node node = ServerLauncher.launch(node(2))) {
            VersionId v0 = seed(node);
            String session = login(node, "admin", "admin");

            assertEquals(v0, json(node).useSession(session).headOf("lib", Branch.DEFAULT)); // token 1, on JSON

            SnapshotStreamClient checkout = checkout(node).useSession(session);
            assertEquals(v0, checkout.checkout("lib", Branch.DEFAULT).version(), "token 2, on the stream");

            TransportException throttled = assertThrows(TransportException.class,
                    () -> checkout.checkout("lib", Branch.DEFAULT),
                    "the shared limiter must refuse a third call on the checkout route");
            assertTrue(throttled.getMessage().contains("429"), throttled.getMessage());
        }
    }

    /**
     * A caller with no session shares one address-keyed budget across both ports.
     *
     * <p>The other sharing case above uses a session, which exercises only half of the key. This is the other
     * branch — {@code "ip:" + remoteAddress} — and it is the half that carries the weaker guarantee, because the
     * two ports derive that address from different objects: the JSON port through {@code ServerExchange}
     * ({@code JdkServerExchange} calls {@code getAddress().getHostAddress()}, {@code JettyServerExchange} calls
     * {@code getRemoteAddr()}), the Hessian port straight off the servlet request. Two implementations of one
     * informal contract — "the client's IP host address, no port" — and nothing held them to it.
     *
     * <p>What that would cost is asymmetric and worth stating. A port suffix on one side alone splits the budget
     * in two; a port suffix on the JSON side makes every request its own bucket, since the ephemeral port
     * changes per connection, and the address-keyed limit then never fires at all. The unauthenticated caller is
     * exactly who that limit exists for — an attacker has no session to key on.
     *
     * <p>{@code login} is unauthenticated and address-keyed, and an anonymous Hessian call is metered before it
     * is authenticated, so the two spend the same bucket. With a budget of two: the login takes one, the first
     * anonymous call takes the other and is refused as unauthenticated, and the second must be refused as
     * <em>throttled</em>. Were the ports keyed apart, that last call would be the Hessian port's first and would
     * come back {@code 401} — so the distinction between the two refusals is the whole assertion.
     */
    @Test
    void anUnauthenticatedCallerSharesOneAddressKeyedBudgetAcrossBothPorts() {
        try (ServerLauncher.Node node = ServerLauncher.launch(node(2))) {
            login(node, "admin", "admin"); // token 1, on the JSON port, keyed by address because it has no session

            HessianRpcClient anonymous = rpc(node); // never told a session
            assertThrows(AuthenticationException.class, () -> anonymous.headOf("lib", Branch.DEFAULT),
                    "token 2: admitted by the limiter, then refused by the guard");

            RuntimeException throttled = assertThrows(RuntimeException.class,
                    () -> anonymous.headOf("lib", Branch.DEFAULT),
                    "the address-keyed budget must be spent, so this call is refused before the guard sees it");
            assertTrue(String.valueOf(throttled.getMessage()).contains("429"),
                    "expected a 429 — an AuthenticationException here means the ports keyed this caller apart "
                            + "and each gave it a budget of its own: " + throttled);
        }
    }

    /**
     * The configured body ceiling reaches this port.
     *
     * <p>The sixth edge control, and it nearly repeated the mistake the other five exist to prevent. It arrived
     * one pass earlier as a constant plus a constructor seam inside the servlet — not on
     * {@code EmbeddedServerPolicy}, not through the SPI, and with no {@code vellum.*} key — which is precisely
     * the "each binding grows its own edge controls" shape that policy record's own javadoc says it exists to
     * stop. An operator could neither raise it for a legitimately large import nor lower it for a hostile
     * network, and nothing said so.
     *
     * <p>It now travels with the other five. This observes the launcher's half: set the key low, and the port
     * refuses a body above it. Paired with a body under the ceiling, because a port that refused everything
     * would satisfy the first assertion and be an outage.
     */
    @Test
    void theConfiguredBodyCeilingReachesTheHessianPort() throws Exception {
        ServerLauncher.Config.Tuning.Operations ops = new ServerLauncher.Config.Tuning.Operations(
                "none", false, 0L, 0L, 50, false, false, List.of(), null, null,
                new ServerLauncher.Config.Tuning.Operations.Tunables(0, 256, 20_000L, 30_000L, 3, false, 4096));
        ServerLauncher.Config.Tuning tuning = new ServerLauncher.Config.Tuning(
                null, 60_000L, null, "INFO", 0, "jdk", 30_000,
                false, false, "none", List.of(), null, null, null, null, null, ops);
        ServerLauncher.Config config = new ServerLauncher.Config(0, 0, 0, null, null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(),
                null, null, 5, 4, null, null, null, null, null, null, 10, tuning);

        try (ServerLauncher.Node node = ServerLauncher.launch(config)) {
            URI rpc = URI.create("http://localhost:" + node.hessianPort() + HessianPaths.RPC_PATH);
            HttpClient http = HttpClient.newHttpClient();

            var oversized = http.send(HttpRequest.newBuilder(rpc)
                            .POST(HttpRequest.BodyPublishers.ofByteArray(new byte[8192])).build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            assertEquals(413, oversized.statusCode(),
                    "the port ran on its own default rather than the configured 4 KiB ceiling — a knob that "
                            + "looks set and is not, which is worse than an absent one");

            var ordinary = http.send(HttpRequest.newBuilder(rpc)
                            .POST(HttpRequest.BodyPublishers.ofByteArray(new byte[512])).build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            assertNotEquals(413, ordinary.statusCode(),
                    "a body under the ceiling was refused too, so this is a closed port and not a cap");
        }
    }

    /**
     * The same ceiling reaches the JSON port, from the same key.
     *
     * <p>Written here, beside the binary port's case, because the pair is the point. This port had a cap on
     * exactly one route — a blob upload — and every other body went through {@code readAllBytes()}. That was
     * symmetric with the Hessian port and unremarkable until the Hessian port got a ceiling, at which point
     * fixing one half had made the other half the weaker one. A control that covers two of a node's three ports
     * is the shape this whole sequence of passes keeps finding.
     */
    @Test
    void theConfiguredBodyCeilingReachesTheJsonPortToo() throws Exception {
        ServerLauncher.Config.Tuning.Operations ops = new ServerLauncher.Config.Tuning.Operations(
                "none", false, 0L, 0L, 50, false, false, List.of(), null, null,
                new ServerLauncher.Config.Tuning.Operations.Tunables(0, 256, 20_000L, 30_000L, 3, false, 4096));
        ServerLauncher.Config.Tuning tuning = new ServerLauncher.Config.Tuning(
                null, 60_000L, null, "INFO", 0, "jdk", 30_000,
                false, false, "none", List.of(), null, null, null, null, null, ops);
        ServerLauncher.Config config = new ServerLauncher.Config(0, 0, 0, null, null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(),
                null, null, 5, 4, null, null, null, null, null, null, 10, tuning);

        try (ServerLauncher.Node node = ServerLauncher.launch(config)) {
            HttpClient http = HttpClient.newHttpClient();
            URI login = URI.create("http://localhost:" + node.repositoryPort() + "/login");
            byte[] oversized = new byte[8192];
            java.util.Arrays.fill(oversized, (byte) 'x');

            var refused = http.send(HttpRequest.newBuilder(login)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofByteArray(oversized)).build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            assertEquals(413, refused.statusCode(),
                    "an 8 KiB body against a 4 KiB ceiling was parsed rather than refused, so this port reads "
                            + "request bodies with no limit while the binary port has one");

            var ordinary = http.send(HttpRequest.newBuilder(login)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"username\":\"admin\",\"password\":\"admin\"}")).build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            assertEquals(200, ordinary.statusCode(),
                    "an ordinary login was refused too, so the cap is a closed port rather than a ceiling");
        }
    }

    // ---- helpers ---------------------------------------------------------------

    /**
     * A node with an ephemeral Hessian port; {@code rateLimitMax} null ⇒ unmetered. The window is a full minute
     * so the budget cannot refill mid-test and turn a real refusal into a flake.
     */
    /**
     * The configured request timeout reaches this port's connector.
     *
     * <p>The launcher's half of the load-control wiring, and the one control of the three that can be observed
     * from outside a launched node: open a socket, send nothing, and watch who closes it. Without the wire the
     * port keeps the connection on Jetty's own default — <b>a knob that looks set and is not</b>, which is worse
     * than an absent one, and which diverges in both directions: an operator raising the timeout for a slow
     * network still gets the default here, and one lowering it for aggressive shedding still gets the default
     * here.
     *
     * <p>The other two controls arrive from the same construction site, so this also witnesses that the port is
     * handed a populated policy rather than {@code EmbeddedServerPolicy.none()}; what each of them then does is
     * {@code HessianLoadControlsTest}'s business, where a blocking endpoint can be supplied.
     */
    @Test
    void theConfiguredRequestTimeoutReachesTheHessianConnector() throws Exception {
        ServerLauncher.Config.Tuning brisk = new ServerLauncher.Config.Tuning(
                null, 1_000L, null, "INFO", 0, "jdk", 500, // half a second, well under Jetty's own default
                false, false, "none", List.of(), null, null);
        ServerLauncher.Config config = new ServerLauncher.Config(0, 0, 0, null, null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(),
                null, null, 5, 4, null, null, null, null, null, null, 10, brisk);

        try (ServerLauncher.Node node = ServerLauncher.launch(config);
             java.net.Socket socket = new java.net.Socket("localhost", node.hessianPort())) {
            socket.setSoTimeout(10_000); // a hang must fail the test, not wedge the suite
            long start = System.nanoTime();
            int eof = socket.getInputStream().read(); // never send a request; just hold the connection open
            long elapsedMillis = (System.nanoTime() - start) / 1_000_000;

            assertEquals(-1, eof, "the server sent bytes to a client that had sent none");
            assertTrue(elapsedMillis < 5_000,
                    "the idle connection survived " + elapsedMillis + "ms against a configured 500ms timeout, so "
                            + "this port is running on the host's default and vellum.request.timeout reaches two "
                            + "of the node's three ports");
        }
    }

    private static ServerLauncher.Config node(Integer rateLimitMax) {
        ServerLauncher.Config.Tuning tuning = rateLimitMax == null ? null
                : new ServerLauncher.Config.Tuning(rateLimitMax, 60_000L, null, "INFO", 0, "jdk", 30_000,
                        true, false, "none", List.of(), null, null);
        return new ServerLauncher.Config(0, 0, 0, null, null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(),
                null, null, 5, 4, null, null, null, null, null, null, 10, tuning);
    }

    private static VersionId seed(ServerLauncher.Node node) {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("b0"), "Book"));
        RepositoryHttpClient json = json(node);
        json.login("admin", "admin");
        return json.share("lib", project, LOG);
    }

    private static String login(ServerLauncher.Node node, String user, String password) {
        return json(node).login(user, password);
    }

    private static RepositoryHttpClient json(ServerLauncher.Node node) {
        return new RepositoryHttpClient(
                URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
    }

    private static AdminHttpClient admin(ServerLauncher.Node node) {
        return new AdminHttpClient(
                URI.create("http://localhost:" + node.adminPort()), HttpClient.newHttpClient());
    }

    private static HessianRpcClient rpc(ServerLauncher.Node node) {
        return new HessianRpcClient(
                URI.create("http://localhost:" + node.hessianPort() + HessianPaths.RPC_PATH));
    }

    private static SnapshotStreamClient checkout(ServerLauncher.Node node) {
        return new SnapshotStreamClient(
                URI.create("http://localhost:" + node.hessianPort() + HessianPaths.CHECKOUT_PATH));
    }

    private static ChangePackage book(String id) {
        List<AbstractOperation> ops = List.of(new CreateDeleteOperation(
                ModelElement.create(ModelElementId.fromString(id), "Book"), false));
        return new ChangePackage(ops, LOG);
    }
}
