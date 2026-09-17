package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.transport.hessian.HessianPaths;
import com.humanfactor.emf.repository.transport.hessian.client.VellumHessianClient;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * Compression on the Hessian port's other two surfaces: the RPC routes and the NDJSON checkout stream.
 *
 * <h2>Three routes, three different answers, and the differences are the content</h2>
 * The framed streaming routes compress unconditionally and in both directions. These two do not, and neither
 * exception is an oversight:
 *
 * <ul>
 *   <li><b>RPC compresses replies above 512 bytes, never below.</b> This route carries {@code headOf} and the
 *       lock calls as well as a change set, and gzip's header and trailer are about twenty bytes against a
 *       reply that can be thirty. The framed routes need no such threshold because the routing is their
 *       threshold; this one has no routing to hide behind.</li>
 *   <li><b>RPC does not compress requests at all</b>, and that is a property of HTTP rather than a gap.
 *       {@code Accept-Encoding} negotiates the response; nothing tells a client, before it sends, whether the
 *       server can decode a compressed request. This port's server is not always ours — a documented
 *       deployment mounts Caucho's own servlet — so the client cannot assume it.</li>
 *   <li><b>Checkout compresses with no threshold</b>, because its length is unknown before it streams and it is
 *       the largest single response the node serves.</li>
 * </ul>
 */
class HessianPortCompressionTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");

    // ---- the checkout stream, which is the biggest number on the port -------------------------------------

    /**
     * A checkout is compressed on the wire and rebuilds into the same project.
     *
     * <p>Both halves, because either alone passes for the wrong reason: a ratio says nothing about whether the
     * snapshot survived, and a correct checkout says nothing about whether anything was saved. The element
     * count and a sampled attribute stand in for "the same project" — a stream that dropped its last line, the
     * classic way to get gzip framing wrong, changes the count.
     */
    @Test
    void aCheckoutIsCompressedAndRebuildsIdentically() throws Exception {
        String url = "jdbc:h2:mem:hessian-checkout-gzip;DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url), datasource(url))) {
            String session = login(node);
            VellumHessianClient c = hessian(node, session);
            seedWide(c, "wide", 500);

            CheckoutResult checkout = c.checkout("wide", Branch.DEFAULT);
            int elements = 0;
            for (ModelElementId ignored : checkout.project().elementIds()) {
                elements++;
            }
            assertEquals(500, elements, "the compressed checkout did not rebuild the whole project");
            assertEquals("Book 499",
                    checkout.project().element(ModelElementId.fromString("e499")).type(),
                    "the last element of the snapshot is wrong or missing — the classic shape of a gzip stream "
                            + "whose trailer was never written");

            byte[] compressed = rawCheckout(node, session, true);
            byte[] plain = rawCheckout(node, session, false);
            assertTrue(compressed.length * 4 < plain.length,
                    "a 500-element checkout was " + compressed.length + " compressed against " + plain.length
                            + " plain, under 4x — this is the largest single response the node serves and the "
                            + "one where compression was measured to be worth the most");
        }
    }

    /** A caller that never offers gzip gets bytes it can read, which is what makes the header meaningful. */
    @Test
    void aCheckoutForACallerThatDoesNotOfferGzipIsNotCompressed() throws Exception {
        String url = "jdbc:h2:mem:hessian-checkout-plain;DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url), datasource(url))) {
            String session = login(node);
            seedWide(hessian(node, session), "plain", 50);

            HttpResponse<byte[]> response = checkoutResponse(node, session, false);
            assertTrue(response.headers().firstValue("content-encoding").isEmpty(),
                    "the node compressed a checkout for a caller that never offered gzip");
            assertTrue(new String(response.body(), java.nio.charset.StandardCharsets.UTF_8).startsWith("{"),
                    "an uncompressed checkout should be readable NDJSON, and this one does not begin with an "
                            + "object — so the node sent gzip without saying so");
        }
    }

    // ---- the RPC routes -----------------------------------------------------------------------------------

    /**
     * A large RPC reply is compressed; a small one is sent as it is.
     *
     * <p>The two are asserted together because the threshold is the claim. Compressing everything would pass a
     * test that only looked at the large case, and it would spend gzip's twenty bytes of framing on every
     * {@code headOf} a syncing client makes — which on this port is one per update, forever.
     */
    @Test
    void aLargeRpcReplyIsCompressedAndASmallOneIsNot() throws Exception {
        String url = "jdbc:h2:mem:hessian-rpc-gzip;DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url), datasource(url))) {
            String session = login(node);
            VellumHessianClient c = hessian(node, session);
            VersionId head = seedWide(c, "rpc", 5);

            // getChanges over the facade is streamed, so the RPC reply this exercises is reached by asking the
            // /rpc route directly for the same thing a syncing client asks it for.
            var rpc = new com.humanfactor.emf.repository.transport.hessian.client.HessianRpcClient(
                    URI.create("http://localhost:" + node.hessianPort() + HessianPaths.RPC_PATH),
                    HttpClient.newHttpClient()).useSession(session);

            assertEquals(head, rpc.headOf("rpc", Branch.DEFAULT),
                    "headOf over RPC broke once its reply started going through the compression check");

            ChangePackage big = renames("rpc", 400);
            var committed = rpc.commit("rpc", Branch.DEFAULT, head, big, LOG, null);
            List<AbstractOperation> changes = rpc.getChanges("rpc", head, committed.id());
            assertEquals(400, changes.size(),
                    "a 400-operation change set did not survive a compressed RPC reply");

            // That the call works says the round trip is self-consistent, which a client and server that both
            // compressed nothing would also be. So the same getChanges is sent by hand, twice, and the bytes
            // that crossed the socket are compared.
            byte[] call = getChangesCall(head, committed.id());
            HttpResponse<byte[]> gzipped = rpcResponse(node, session, call, true);
            HttpResponse<byte[]> plain = rpcResponse(node, session, call, false);

            assertEquals("gzip", gzipped.headers().firstValue("content-encoding").orElse(null),
                    "a 400-operation change set came back from /rpc uncompressed despite the caller offering "
                            + "gzip; the reply is far over the 512-byte threshold");
            assertTrue(plain.headers().firstValue("content-encoding").isEmpty(),
                    "the node compressed an RPC reply for a caller that never offered gzip");
            assertTrue(gzipped.body().length * 3 < plain.body().length,
                    "the compressed RPC reply was " + gzipped.body().length + " bytes against "
                            + plain.body().length + " plain, under 3x. Hessian is dense, so the ratio here is "
                            + "smaller than on the JSON port by design — but not this small.");
        }
    }

    /**
     * The RPC route leaves a small reply alone, observed on the wire rather than inferred from calls working.
     *
     * <p>Sent by hand because a working client proves only that the round trip is consistent: a client that
     * compressed everything and a server that compressed everything agree with each other perfectly.
     */
    @Test
    void aSmallRpcReplyCrossesTheWireUncompressed() throws Exception {
        String url = "jdbc:h2:mem:hessian-rpc-small;DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url), datasource(url))) {
            String session = login(node);
            VellumHessianClient c = hessian(node, session);
            VersionId head = seedWide(c, "small", 2);

            var rpc = new com.humanfactor.emf.repository.transport.hessian.client.HessianRpcClient(
                    URI.create("http://localhost:" + node.hessianPort() + HessianPaths.RPC_PATH),
                    HttpClient.newHttpClient()).useSession(session);
            assertEquals(head, rpc.headOf("small", Branch.DEFAULT), "headOf did not answer");

            // The same call, hand-built, so the response headers are visible. The body is whatever the previous
            // line already proved works; what is asserted here is only that a reply this size is left alone.
            HttpResponse<byte[]> response = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + node.hessianPort()
                                    + HessianPaths.RPC_PATH))
                            .header("Content-Type", "x-application/hessian")
                            .header("Accept-Encoding", "gzip")
                            .header("X-Session-Id", session)
                            .POST(HttpRequest.BodyPublishers.ofByteArray(headOfCall()))
                            .build(),
                    HttpResponse.BodyHandlers.ofByteArray());

            assertEquals(200, response.statusCode(), "the hand-built headOf call was refused");
            assertTrue(response.body().length < 512,
                    "the probe reply is " + response.body().length + " bytes, at or over the 512-byte "
                            + "threshold — it no longer exercises the small case at all");
            assertTrue(response.headers().firstValue("content-encoding").isEmpty(),
                    "a " + response.body().length + "-byte RPC reply was gzipped, which costs about twenty "
                            + "bytes of header and trailer to save nothing; the threshold is not being applied");
        }
    }

    // ---- helpers ------------------------------------------------------------------------------------------

    /** One hand-built RPC call, so the response headers and the bytes on the socket are both visible. */
    private static HttpResponse<byte[]> rpcResponse(ServerLauncher.Node node, String session, byte[] call,
                                                    boolean offerGzip) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + node.hessianPort()
                        + HessianPaths.RPC_PATH))
                .header("Content-Type", "x-application/hessian")
                .header("X-Session-Id", session)
                .POST(HttpRequest.BodyPublishers.ofByteArray(call));
        if (offerGzip) {
            b.header("Accept-Encoding", "gzip");
        }
        // ofByteArray: java.net.http does not decode gzip, so this is exactly what crossed the socket.
        return HttpClient.newHttpClient().send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    /** {@code getChanges("rpc", from, to)} — through the domain serializer, since VersionId is a domain type. */
    private static byte[] getChangesCall(VersionId from, VersionId to) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        com.caucho.hessian.io.Hessian2Output h = new com.caucho.hessian.io.Hessian2Output(out);
        h.setSerializerFactory(com.humanfactor.emf.repository.transport.hessian
                .HessianDomainSerializerFactory.serializerFactory());
        h.call("getChanges", new Object[] {"rpc", from, to});
        h.flush();
        return out.toByteArray();
    }

    /** A Hessian 2 call envelope for {@code headOf("small", "trunk")}, built the way the proxy builds one. */
    private static byte[] headOfCall() throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        com.caucho.hessian.io.Hessian2Output h = new com.caucho.hessian.io.Hessian2Output(out);
        h.call("headOf", new Object[] {"small", Branch.DEFAULT});
        h.flush();
        return out.toByteArray();
    }

    private static HttpResponse<byte[]> checkoutResponse(ServerLauncher.Node node, String session,
                                                         boolean offerGzip) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + node.hessianPort()
                        + HessianPaths.CHECKOUT_PATH + "?project="
                        + (offerGzip ? "wide" : "plain") + "&branch=" + Branch.DEFAULT))
                .header("X-Session-Id", session)
                .GET();
        if (offerGzip) {
            b.header("Accept-Encoding", "gzip");
        }
        // ofByteArray, deliberately: java.net.http does not decode gzip, so this is what crossed the socket.
        return cleartext().send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static byte[] rawCheckout(ServerLauncher.Node node, String session, boolean offerGzip)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + node.hessianPort()
                        + HessianPaths.CHECKOUT_PATH + "?project=wide&branch=" + Branch.DEFAULT))
                .header("X-Session-Id", session)
                .GET();
        if (offerGzip) {
            b.header("Accept-Encoding", "gzip");
        }
        return cleartext().send(b.build(), HttpResponse.BodyHandlers.ofByteArray()).body();
    }

    /**
     * A client pinned to HTTP/1.1, matching what the production cleartext clients now do.
     *
     * <p>Not a workaround for a flake: this test asserts what <em>crossed the socket</em>, and the JDK's default
     * client offers {@code Upgrade: h2c} on a cleartext connection, so with the default it is asserting about a
     * transport it did not choose and cannot see. A run of this class once died in the JDK's HTTP/2
     * {@code FramesDecoder} — "Frame type(58) length(6648610) exceeds MAX_FRAME_SIZE(16384)", which is the
     * response's own bytes read as a frame header — and it has not reproduced since, in five full-module runs or
     * a forty-request probe that forced HTTP/2 directly. So the pin is here because it makes the test measure the
     * thing it names, and the flake is unexplained rather than fixed. See {@code CleartextHttpVersion}.
     */
    private static HttpClient cleartext() {
        return HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    }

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

    private static String login(ServerLauncher.Node node) {
        return new RepositoryHttpClient(
                URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient())
                .login("admin", "secret");
    }

    private static VellumHessianClient hessian(ServerLauncher.Node node, String session) {
        return new VellumHessianClient(URI.create("http://localhost:" + node.hessianPort()),
                HttpClient.newHttpClient()).useSession(session);
    }

    /** A project of {@code n} elements, so a checkout is big enough for the ratio to mean something. */
    private static VersionId seedWide(VellumHessianClient c, String projectId, int n) {
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < n; i++) {
            project.addElement(ModelElement.create(ModelElementId.fromString("e" + i), "Book " + i));
        }
        return c.projects().share(projectId, project, LOG, null, null, null).id();
    }

    private static ChangePackage renames(String projectId, int n) {
        List<AbstractOperation> operations = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) {
            operations.add(new com.humanfactor.emf.repository.operation.AttributeOperation(
                    ModelElementId.fromString("e" + (i % 5)), "title", null, "title-" + i));
        }
        return new ChangePackage(operations, LOG);
    }
}
