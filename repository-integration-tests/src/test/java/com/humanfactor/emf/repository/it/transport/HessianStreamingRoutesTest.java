package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.transport.EmbeddedServerPolicy;
import com.humanfactor.emf.repository.transport.EndpointResolver;
import com.humanfactor.emf.repository.transport.hessian.HessianFrames;
import com.humanfactor.emf.repository.transport.hessian.HessianPaths;
import com.humanfactor.emf.repository.transport.hessian.HessianTypeAllowlist;
import com.humanfactor.emf.repository.transport.hessian.client.HybridRepositoryClient;
import com.humanfactor.emf.repository.transport.hessian.server.HessianStreamServlet;
import com.humanfactor.emf.repository.transport.hessian.client.VellumHessianClient;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * The Hessian port's two framed streaming routes, against a launched node.
 *
 * <h2>Why this test exists at the node level and not beside the client</h2>
 * The hybrid dialect had two tests before it was adopted — {@code HybridTransportTest} and
 * {@code HybridTlsTransportTest} — and both passed for its whole undeployed life while the transport was, in
 * three separate ways, unfit to mount. Both stand a {@code HybridRepositoryServer} up on its own socket with
 * {@code EndpointResolver.fixed}: one endpoint, served to every caller, with no session, no edge policy and no
 * launcher. That configuration cannot observe a missing credential, because there is nothing to authenticate
 * against; it cannot observe a missing rate limit, because there is no policy; and it cannot observe an
 * unbounded frame, because the only client is the honest one.
 *
 * <p>So the gap was never "the streaming wire does not work" — it did, and those two tests proved it. The gap
 * was every property that only exists once the wire is behind a node's front door. This test is at the node
 * level for exactly that reason, and each case below is one of the properties the old pair could not have had.
 */
class HessianStreamingRoutesTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");
    private static final ModelElementId BOOK = ModelElementId.fromString("b0");

    // ---- the capability itself ----------------------------------------------------------------------------

    /**
     * A commit at or above the threshold lands, and does so over {@code /commit-stream} rather than over RPC.
     *
     * <p>Both halves are asserted because either alone is satisfiable by the wrong thing: that the commit landed
     * is equally true of the RPC route this is meant to replace, and that the client <em>chose</em> the stream
     * proves only a decision, not a delivery. Together they say the framed route carried a real change package
     * onto a real store.
     */
    @Test
    void aCommitOverTheThresholdIsStreamedAndLands() throws Exception {
        String url = "jdbc:h2:mem:hessian-stream-commit;DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url), datasource(url))) {
            VellumHessianClient c = hessian(node, login(node)).withStreamThreshold(4);
            VersionId head = seed(c, "streamed");

            ChangePackage big = renames(6);
            Version committed = c.sync().commit("streamed", Branch.DEFAULT, head, big, LOG, null);

            assertEquals("stream", c.lastCommitTransport(),
                    "a six-operation commit against a threshold of four went over RPC, so the routing did not "
                            + "choose the framed route and everything below passes on the wire it was meant to "
                            + "replace");
            assertEquals(committed.id(), c.sync().headOf("streamed", Branch.DEFAULT),
                    "the streamed commit did not become the head, so the framed route accepted a change package "
                            + "and dropped it");
            assertEquals(6, c.sync().getChanges("streamed", head, committed.id()).size(),
                    "the store did not return the six operations the streamed commit carried");
        }
    }

    /**
     * {@code getChanges} is streamed on every call, whatever its size, and returns the operations in order.
     *
     * <p>Order matters and is easy to lose: the route writes a status frame and then one frame per operation, so
     * an implementation that collected frames into a set, or that let the status frame be read as an operation,
     * would still return the right count.
     */
    @Test
    void changesComeBackFramedAndInOrder() throws Exception {
        String url = "jdbc:h2:mem:hessian-stream-changes;DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url), datasource(url))) {
            VellumHessianClient c = hessian(node, login(node));
            VersionId head = seed(c, "changes");

            Version committed = c.sync().commit("changes", Branch.DEFAULT, head, renames(5), LOG, null);
            List<AbstractOperation> changes = c.sync().getChanges("changes", head, committed.id());

            assertEquals(5, changes.size(), "the change stream returned the wrong number of operations");
            for (int i = 0; i < 5; i++) {
                assertEquals("title-" + i, ((AttributeOperation) changes.get(i)).newValue(),
                        "operation " + i + " came back out of order, so the frames are being collected rather "
                                + "than read as a sequence");
            }
        }
    }

    // ---- the properties the pre-adoption tests could not have had -----------------------------------------

    /**
     * The streaming routes are behind the same front door as the RPC ones: no session, no service.
     *
     * <p>This is the defect adoption actually had to fix. {@code HybridRepositoryClient} set {@code Content-Type}
     * on its streaming requests and nothing else, so against a resolver-backed node every streamed call would
     * have arrived as an anonymous caller — while the RPC half, which authenticates through Hessian's connection
     * factory, kept working. A port where the bulk routes are open and the chatty ones are guarded is worse than
     * one with no guard at all, because it looks guarded.
     */
    @Test
    void anUnauthenticatedCallerIsRefusedOnBothStreamingRoutes() throws Exception {
        String url = "jdbc:h2:mem:hessian-stream-guard;DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url), datasource(url))) {
            seed(hessian(node, login(node)), "guarded");

            VellumHessianClient anonymous = new VellumHessianClient(
                    URI.create("http://localhost:" + node.hessianPort()), HttpClient.newHttpClient())
                    .withStreamThreshold(1);

            assertThrows(RuntimeException.class,
                    () -> anonymous.sync().getChanges("guarded", VersionId.of("v0"), VersionId.of("v1")),
                    "the change stream served a caller with no session");
            assertThrows(RuntimeException.class,
                    () -> anonymous.sync().commit("guarded", Branch.DEFAULT, VersionId.of("v0"), renames(3),
                            LOG, null),
                    "the commit stream accepted a change package from a caller with no session");
        }
    }

    /**
     * A frame declaring more than the ceiling is refused on its declared length, before its body is read.
     *
     * <p>Sent as a hand-built request rather than through the client, because no client this repository ships
     * would produce it — which is the point. The length prefix is four bytes the peer chooses, and until these
     * routes were mounted it was read and honoured: {@code readNBytes(size)} on a number a stranger picked.
     *
     * <p>The assertion is that the node answers rather than dies: the connection is not left hanging and the
     * reply is a frame the client can read, which is what separates a refusal from a truncation.
     */
    @Test
    void aFrameDeclaringMoreThanTheCeilingIsRefused() throws Exception {
        String url = "jdbc:h2:mem:hessian-stream-frame;DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url), datasource(url))) {
            String session = login(node);
            seed(hessian(node, session), "framed");

            // A prefix claiming 1 GiB, then nothing. Under the old codec this asked the node to accumulate a
            // gigabyte; under the new one the number is compared to the ceiling before a byte is read.
            byte[] hostile = {0x40, 0, 0, 0};
            HttpResponse<byte[]> response = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + node.hessianPort()
                                    + HessianPaths.COMMIT_STREAM_PATH))
                            .header("Content-Type", "x-application/hessian")
                            .header("X-Session-Id", session)
                            .version(HttpClient.Version.HTTP_1_1)
                            .POST(HttpRequest.BodyPublishers.ofByteArray(hostile))
                            .build(),
                    HttpResponse.BodyHandlers.ofByteArray());

            assertEquals(200, response.statusCode(),
                    "an over-sized frame should be refused in band, as the RPC route refuses in band");
            assertTrue(response.body().length > 0,
                    "the node answered an over-sized frame declaration with an empty body, so the refusal is a "
                            + "dropped connection rather than something a client can read");
            assertTrue(String.valueOf(HessianFrames.readFrame(
                            new java.io.ByteArrayInputStream(response.body()),
                            HessianTypeAllowlist.strict().serializerFactory()))
                            .contains("frame limit"),
                    "the reply frame does not say the frame limit was what refused it");
        }
    }

    /**
     * The node still serves the port after a hostile frame — the refusal is per request, not per process.
     *
     * <p>Separate from the case above because they fail differently: that one says the refusal is legible, this
     * one says it is survivable. A guard that answers correctly and then leaves the connector wedged is a denial
     * of service with a good error message.
     */
    @Test
    void thePortKeepsServingAfterAFrameIsRefused() throws Exception {
        String url = "jdbc:h2:mem:hessian-stream-survives;DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url), datasource(url))) {
            String session = login(node);
            VellumHessianClient c = hessian(node, session).withStreamThreshold(2);
            VersionId head = seed(c, "survives");

            HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + node.hessianPort()
                                    + HessianPaths.COMMIT_STREAM_PATH))
                            .header("Content-Type", "x-application/hessian")
                            .header("X-Session-Id", session)
                            .version(HttpClient.Version.HTTP_1_1)
                            .POST(HttpRequest.BodyPublishers.ofByteArray(new byte[] {0x40, 0, 0, 0}))
                            .build(),
                    HttpResponse.BodyHandlers.ofByteArray());

            Version after = c.sync().commit("survives", Branch.DEFAULT, head, renames(4), LOG, null);
            assertEquals(after.id(), c.sync().headOf("survives", Branch.DEFAULT),
                    "a streamed commit after a refused frame did not land, so one hostile request took the route "
                            + "down for everyone");
        }
    }

    /**
     * A commit below the threshold still goes over RPC — the routing is a choice, not a migration.
     *
     * <p>The control for every case above. Without it, "the streaming route works" is equally consistent with
     * everything having moved onto it, which would have quietly given the chattiest calls a framed round trip
     * they do not need and made the threshold a dead knob.
     */
    @Test
    void aSmallCommitStillTakesTheRpcRoute() throws Exception {
        String url = "jdbc:h2:mem:hessian-stream-small;DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url), datasource(url))) {
            VellumHessianClient c = hessian(node, login(node)).withStreamThreshold(100);
            VersionId head = seed(c, "small");

            Version committed = c.sync().commit("small", Branch.DEFAULT, head, renames(2), LOG, null);
            assertEquals("rpc", c.lastCommitTransport(),
                    "a two-operation commit against a threshold of a hundred was streamed: the chatty calls have "
                            + "been migrated onto the framed route rather than routed away from it");
            assertEquals(committed.id(), c.sync().headOf("small", Branch.DEFAULT),
                    "a small commit no longer lands over RPC");
            assertNotEquals(head, committed.id(), "the commit produced no new version");
        }
    }

    // ---- compression, which is a granularity decision before it is a feature ------------------------------

    /**
     * A streamed commit is gzipped on the wire, and as one member rather than one per frame.
     *
     * <p>Measured against a recording server rather than a launched node, because the number this asserts is the
     * <em>client's</em> output and nothing downstream can report it: by the time a node has the body it has
     * already inflated it. The stand-in speaks the same wire — it inflates, reads the frames, and replies with a
     * result frame — so the client cannot tell it apart, and every byte it receives is a byte the client sent.
     *
     * <p>The ratio is the assertion, not the header. Per-frame compression of these payloads is <em>larger</em>
     * than sending them plain — 1.04–1.06× across every size, because an operation frame is ~150 bytes against
     * gzip's ~20 bytes of framing, with no dictionary carried across frames. So a floor well above 1× fails for
     * per-frame, fails for no compression, and passes only for a shared dictionary.
     */
    @Test
    void aStreamedCommitIsCompressedAsOneMemberNotOnePerFrame() throws Exception {
        RecordingCommitStream recorder = new RecordingCommitStream().start();
        try {
            HybridRepositoryClient client = new HybridRepositoryClient(
                    URI.create("http://localhost:" + recorder.port()),
                    HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build())
                    .withStreamThreshold(4);

            client.commit("p", Branch.DEFAULT, VersionId.of("v0"), renames(400), LOG, null);

            int plain = framedBytes(400);
            assertEquals("gzip", recorder.contentEncoding(),
                    "the client sent a streamed commit without declaring gzip");
            assertTrue(recorder.received() > 0, "no request body reached the recorder");
            assertTrue(recorder.received() * 4 < plain,
                    "a 400-operation streamed commit put " + recorder.received() + " bytes on the wire against "
                            + plain + " raw framed bytes — under 4x, which is what per-frame compression, or "
                            + "none at all, looks like. The saving is the shared dictionary, so this ratio is "
                            + "the only thing that tells whole-stream apart from the alternatives.");
            assertEquals(401, recorder.frames(),
                    "the recorder decoded " + recorder.frames() + " frames from one gzip member, not the header "
                            + "plus 400 operations — so the stream does not inflate back into the frames that "
                            + "went into it");
        } finally {
            recorder.stop();
        }
    }

    /**
     * The change stream is compressed for a caller that admits gzip, and byte-identical in content either way.
     *
     * <p>Both halves matter: the second is what says compression is a transport concern and not a change to what
     * the route returns, and it is the assertion that would catch a deflater accidentally consuming the status
     * frame or dropping the last operation when the trailer is written.
     */
    @Test
    void theChangeStreamIsCompressedAndDecodesIdentically() throws Exception {
        String url = "jdbc:h2:mem:hessian-stream-gzip-down;DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url), datasource(url))) {
            String session = login(node);
            VellumHessianClient c = hessian(node, session);
            VersionId head = seed(c, "downstream");
            Version committed = c.sync().commit("downstream", Branch.DEFAULT, head, renames(300), LOG, null);

            List<AbstractOperation> viaClient = c.sync().getChanges("downstream", head, committed.id());
            assertEquals(300, viaClient.size(), "the compressed change stream lost operations");
            for (int i = 0; i < 300; i++) {
                assertEquals("title-" + i, ((AttributeOperation) viaClient.get(i)).newValue(),
                        "operation " + i + " differs after a compressed round trip");
            }

            // The same call by hand, once offering gzip and once not, so the header and the saving are observed
            // rather than inferred from the client working.
            // A LinkedHashMap, not Map.of: Hessian reflects over the map it is handed, and the JDK's immutable
            // maps need --add-opens java.base/java.util. Production never hits this because the client builds
            // its frames with LinkedHashMap; a test that used Map.of would be failing on its own scaffolding.
            Map<String, Object> queryMap = new java.util.LinkedHashMap<>();
            queryMap.put("projectId", "downstream");
            queryMap.put("from", head.value());
            queryMap.put("to", committed.id().value());
            byte[] query = HessianFrames.frame(queryMap, HessianTypeAllowlist.strict().serializerFactory());
            HttpResponse<byte[]> compressed = raw(node, session, query, true);
            HttpResponse<byte[]> plain = raw(node, session, query, false);

            assertEquals("gzip", compressed.headers().firstValue("content-encoding").orElse(null),
                    "the node did not compress a change stream for a caller that offered gzip");
            assertTrue(plain.headers().firstValue("content-encoding").isEmpty(),
                    "the node compressed a change stream for a caller that never offered gzip");
            assertTrue(compressed.body().length * 4 < plain.body().length,
                    "the compressed change stream was " + compressed.body().length + " bytes against "
                            + plain.body().length + " plain — under 4x is per-frame territory, not whole-stream");
        }
    }

    /**
     * A compressed request body is measured <b>after</b> it inflates, not before.
     *
     * <p>Mounted on a bare Jetty with a 64 KiB ceiling rather than against a launched node, and that is the
     * point rather than convenience. A node's default ceiling is 256 MiB, so a bomb small enough to be a
     * plausible request inflates to less than the limit and <em>neither</em> ordering refuses it — a version of
     * this test written against a node passed with the cap on the wrong side of the decompressor, which is
     * exactly the false pass it exists to prevent. The ceiling has to be small enough that the two orderings
     * disagree.
     *
     * <p>The assertion is that the refusal <em>names the byte limit</em>, not merely that something failed.
     * With the cap outside the decompressor the compressed body sails under it, every frame inflates, and the
     * commit succeeds; with the cap underneath, the read stops mid-stream and says so. Only the message tells
     * those apart, because the status is 200 either way — this route reports in band.
     */
    @Test
    void aRequestThatInflatesPastTheCeilingIsRefused() throws Exception {
        int ceiling = 64 * 1024;
        Server jetty = new Server();
        ServerConnector connector = new ServerConnector(jetty);
        connector.setPort(0);
        jetty.addConnector(connector);
        ServletContextHandler context = new ServletContextHandler("/");
        context.addServlet(new HessianStreamServlet(
                EndpointResolver.fixed(new AcceptingEndpoint()),
                new EmbeddedServerPolicy(null, null, null, 0, null, ceiling),
                HessianStreamServlet.Route.COMMIT), HessianPaths.COMMIT_STREAM_PATH);
        jetty.setHandler(context);
        jetty.start();
        try {
            // Real frames, so the only thing that can refuse this is the ceiling. A body of zeros would be
            // refused as a malformed frame whichever side of the decompressor the cap sat on.
            var factory = HessianTypeAllowlist.strict().serializerFactory();
            ByteArrayOutputStream sink = new ByteArrayOutputStream();
            try (java.util.zip.GZIPOutputStream g = new java.util.zip.GZIPOutputStream(sink)) {
                Map<String, Object> header = new java.util.LinkedHashMap<>();
                header.put("projectId", "bomb");
                header.put("branch", Branch.DEFAULT);
                header.put("expectedBase", "v0");
                header.put("log", com.humanfactor.emf.repository.transport.WireCodec.encodeLog(LOG));
                header.put("owner", "admin");
                g.write(HessianFrames.frame(header, factory));
                for (AbstractOperation op : renames(20_000).operations()) {
                    g.write(HessianFrames.frame(
                            com.humanfactor.emf.repository.transport.WireCodec.encodeOp(op), factory));
                }
            }
            byte[] bomb = sink.toByteArray();
            assertTrue(bomb.length < ceiling,
                    "the probe is " + bomb.length + " compressed bytes, already over the " + ceiling
                            + "-byte ceiling — it would be refused on its wire size and prove nothing about "
                            + "which side of the decompressor the cap is on");

            HttpResponse<byte[]> response = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + connector.getLocalPort()
                                    + HessianPaths.COMMIT_STREAM_PATH))
                            .header("Content-Type", "x-application/hessian")
                            .header("Content-Encoding", "gzip")
                            .version(HttpClient.Version.HTTP_1_1)
                            .POST(HttpRequest.BodyPublishers.ofByteArray(bomb))
                            .build(),
                    HttpResponse.BodyHandlers.ofByteArray());

            String reply = String.valueOf(HessianFrames.readFrame(
                    new java.io.ByteArrayInputStream(response.body()), factory));
            assertTrue(reply.contains("-byte limit"),
                    "a body of " + bomb.length + " compressed bytes inflating well past the " + ceiling
                            + "-byte ceiling was answered with \"" + reply + "\". The ceiling is being applied "
                            + "to the compressed size, which is a limit on nothing: it still refuses at its "
                            + "number, so every test of it passes, while a few tens of kilobytes now buy "
                            + "megabytes of decoding.");
        } finally {
            jetty.stop();
        }
    }

    /** Accepts any commit — so nothing but the ceiling can refuse the body above. */
    private static final class AcceptingEndpoint implements com.humanfactor.emf.repository.api.RepositoryEndpoint {
        @Override
        public VersionId headOf(String projectId, String branch) {
            return VersionId.of("v0");
        }

        @Override
        public List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
            return List.of();
        }

        @Override
        public com.humanfactor.emf.repository.api.LockToken acquireLock(String projectId, String owner) {
            return null;
        }

        @Override
        public void releaseLock(String projectId, com.humanfactor.emf.repository.api.LockToken token) {
        }

        @Override
        public Version commit(String projectId, String branch, VersionId expectedBase,
                              ChangePackage changePackage, LogMessage log, String owner) {
            return new Version(VersionId.of("v1"), branch, 1, null, null, changePackage, null);
        }
    }

    // ---- helpers ------------------------------------------------------------------------------------------

    private static ServerLauncher.Config config(String jdbcUrl) {
        return ServerLauncher.Config.fromEnvironment(Map.of(
                "VELLUM_REPOSITORY_PORT", "0",
                "VELLUM_ADMIN_PORT", "0",
                "VELLUM_HESSIAN_PORT", "0",
                "VELLUM_USERS", "admin:secret",
                "VELLUM_OPERATORS", "admin",
                "VELLUM_DB_URL", jdbcUrl));
    }

    private static JdbcDataSource datasource(String url) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(url);
        return ds;
    }

    /** Minted on the JSON port, because this binding deliberately cannot log in. */
    private static String login(ServerLauncher.Node node) {
        return new RepositoryHttpClient(
                URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient())
                .login("admin", "secret");
    }

    private static VellumHessianClient hessian(ServerLauncher.Node node, String session) {
        return new VellumHessianClient(URI.create("http://localhost:" + node.hessianPort()),
                HttpClient.newHttpClient()).useSession(session);
    }

    private static VersionId seed(VellumHessianClient c, String projectId) {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(BOOK, "Book"));
        return c.projects().share(projectId, project, LOG, null, null, null).id();
    }

    /** {@code n} attribute operations, each distinguishable, so order can be asserted rather than only size. */
    private static ChangePackage renames(int n) {
        List<AbstractOperation> operations = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            operations.add(new AttributeOperation(BOOK, "title", null, "title-" + i));
        }
        return new ChangePackage(operations, LOG);
    }

    /** The raw framed size of an n-operation commit body, for comparison against what crosses the socket. */
    private static int framedBytes(int n) {
        var factory = HessianTypeAllowlist.strict().serializerFactory();
        int total = 0;
        for (AbstractOperation op : renames(n).operations()) {
            total += HessianFrames.frame(
                    com.humanfactor.emf.repository.transport.WireCodec.encodeOp(op), factory).length;
        }
        return total;
    }

    /** One hand-built change-stream request, offering gzip or not. */
    private static HttpResponse<byte[]> raw(ServerLauncher.Node node, String session, byte[] query,
                                            boolean offerGzip) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + node.hessianPort()
                        + HessianPaths.CHANGES_STREAM_PATH))
                .header("Content-Type", "x-application/hessian")
                .header("X-Session-Id", session)
                .version(HttpClient.Version.HTTP_1_1)
                .POST(HttpRequest.BodyPublishers.ofByteArray(query));
        if (offerGzip) {
            b.header("Accept-Encoding", "gzip");
        }
        // ofByteArray, deliberately: the JDK client neither offers nor decodes gzip on its own, so what comes
        // back here is exactly what crossed the socket.
        return HttpClient.newHttpClient().send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    /**
     * A stand-in {@code /commit-stream} that records what the client actually put on the socket.
     *
     * <p>Deliberately not a mock: it inflates and decodes the frames, so a client that sent a truncated member
     * or mis-framed body fails here rather than being recorded as a small number and called efficient.
     */
    private static final class RecordingCommitStream {
        private final com.sun.net.httpserver.HttpServer http;
        private volatile long received;
        private volatile int frames;
        private volatile String contentEncoding;

        RecordingCommitStream() throws Exception {
            http = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress(0), 0);
            http.createContext(HessianPaths.COMMIT_STREAM_PATH, exchange -> {
                contentEncoding = exchange.getRequestHeaders().getFirst("Content-Encoding");
                byte[] onTheWire = exchange.getRequestBody().readAllBytes();
                received = onTheWire.length;

                var factory = HessianTypeAllowlist.strict().serializerFactory();
                int count = 0;
                try (InputStream in = new java.util.zip.GZIPInputStream(
                        new java.io.ByteArrayInputStream(onTheWire))) {
                    for (Object frame = HessianFrames.readFrame(in, factory); frame != null;
                         frame = HessianFrames.readFrame(in, factory)) {
                        count++;
                    }
                }
                frames = count;

                Map<String, Object> result = new java.util.LinkedHashMap<>();
                Map<String, Object> version = new java.util.LinkedHashMap<>();
                version.put("version", "v1");
                version.put("branch", Branch.DEFAULT);
                version.put("sequence", 1L);
                result.put("result", version);
                exchange.sendResponseHeaders(200, 0);
                try (OutputStream out = exchange.getResponseBody()) {
                    HessianFrames.writeFrame(out, result, factory);
                }
                exchange.close();
            });
        }

        RecordingCommitStream start() {
            http.start();
            return this;
        }

        void stop() {
            http.stop(0);
        }

        int port() {
            return http.getAddress().getPort();
        }

        long received() {
            return received;
        }

        int frames() {
            return frames;
        }

        String contentEncoding() {
            return contentEncoding;
        }
    }
}
