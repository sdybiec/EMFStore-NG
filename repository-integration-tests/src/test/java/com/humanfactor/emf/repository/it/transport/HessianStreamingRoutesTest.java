package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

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
import com.humanfactor.emf.repository.transport.hessian.HessianFrames;
import com.humanfactor.emf.repository.transport.hessian.HessianPaths;
import com.humanfactor.emf.repository.transport.hessian.HessianTypeAllowlist;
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
        return c.projects().share(projectId, project, LOG, null, null).id();
    }

    /** {@code n} attribute operations, each distinguishable, so order can be asserted rather than only size. */
    private static ChangePackage renames(int n) {
        List<AbstractOperation> operations = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            operations.add(new AttributeOperation(BOOK, "title", null, "title-" + i));
        }
        return new ChangePackage(operations, LOG);
    }
}
