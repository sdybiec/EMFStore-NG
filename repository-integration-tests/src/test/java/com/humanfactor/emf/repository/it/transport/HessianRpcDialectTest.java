package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.api.UpdateSpan;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.transport.hessian.HessianPaths;
import com.humanfactor.emf.repository.transport.hessian.client.HessianRpcClient;
import com.humanfactor.emf.repository.transport.hessian.client.VellumHessianClient;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * The interface-proxy Hessian dialect, driven directly through {@link HessianRpcClient}.
 *
 * <h2>Why this exists, which is a story about a guard going quiet</h2>
 * Three properties of this dialect were falsified through {@code HessianFleetSeamsTest} and
 * {@code HessianTortureTest}, both of which reach the port through {@link VellumHessianClient}. When that facade
 * was rewired to route {@code sync()} through {@code HybridRepositoryClient}, those two tests stopped using the
 * RPC dialect for the calls in question — a tokened commit now always streams, and a bulk change set is framed —
 * and <b>three falsification rows went GREEN</b>: injecting each defect no longer made any test fail. The claims
 * were still true and no longer checked.
 *
 * <p>The rows were not re-aimed at the streaming path, because that would have traded one uncovered dialect for
 * another. {@link HessianRpcClient} is public, documented, and reachable by any caller that constructs it —
 * {@code docs/deployment.md}'s route table describes exactly this surface. So the rows stay anchored on the RPC
 * code and point here instead, at a client that still drives it.
 *
 * <p>The general failure is worth more than the three instances: <b>changing which path a facade takes silently
 * un-tests everything that was only reachable through the old one.</b> Nothing edits those rows, nothing edits
 * the code they anchor, and the suite stays green. Only a full replay finds it.
 */
class HessianRpcDialectTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");
    private static final ModelElementId BOOK = ModelElementId.fromString("b0");

    /**
     * A tokened commit over RPC carries its token, and a replay of it is recognised as a duplicate.
     *
     * <p>Falsified two ways, which is why it is one test rather than two. Drop the token on the way out
     * ({@code hessian-commit-token-marshalled}) and the replay is attempted for real, so optimistic concurrency
     * rejects it as stale — a client that asked for idempotency being told its retry conflicts, which is the
     * opposite of the answer the token exists to produce. Disable Hessian's overload mangling
     * ({@code hessian-overload-mangled}) and the two same-named {@code commit} methods collide on the wire before
     * any of that can happen.
     *
     * <p>Both were previously proven through the facade. Neither is reachable that way any more: a tokened commit
     * through {@code VellumHessianClient} streams to {@code /commit-stream} and never touches this overload.
     */
    @Test
    void aTokenedCommitOverRpcIsRecognisedAsADuplicate() throws Exception {
        String url = "jdbc:h2:mem:rpc-dialect-token;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);

        try (ServerLauncher.Node node = ServerLauncher.launch(config(url), ds)) {
            String session = login(node);
            VersionId head = seed(node, session, "tokened");
            HessianRpcClient rpc = rpc(node, session);

            CommitToken token = new CommitToken("t1");
            Version first = rpc.commit("tokened", Branch.DEFAULT, head, retitle("v1"), LOG, null, token);
            Version replayed = rpc.commit("tokened", Branch.DEFAULT, head, retitle("v1"), LOG, null, token);

            assertEquals(first.id(), replayed.id(),
                    "the replay was not recognised: the token never left the client over the RPC dialect, so the "
                            + "second commit was attempted for real against a base that had moved");
            assertEquals(1, rows(ds, "commit_tokens"),
                    "no row in `commit_tokens` after a tokened commit over the RPC dialect");
        }
    }

    /**
     * A change set committed over RPC is <b>stored</b> in the order it was sent — read back over the JSON port.
     *
     * <h2>Why the read-back is on a different transport, which took a failed attempt to see</h2>
     * The obvious version of this test commits over RPC and reads back over RPC, and it <b>passes with the
     * defect injected</b>. {@code HessianDomainSerializerFactory} writes collections on both legs, so a fault
     * that reverses on write reverses the commit going out and the change set coming back, and the two cancel.
     * The round trip is self-consistent and wrong, which is the definition of a test satisfied by symmetry
     * rather than by correctness.
     *
     * <p>So the read-back goes over the JSON port, which shares no serializer with this dialect. One reversal
     * survives and the assertion sees it. That also makes the claim the right one: what matters is not that RPC
     * round-trips its own encoding, but that what the <em>server stores</em> is what the client sent.
     *
     * <p>Order rather than size, because operations are not commutative — a create followed by an attribute set
     * is not the same span as the reverse — so a reordering client commits history that cannot replay while the
     * count stays perfect.
     */
    @Test
    void aChangeSetCommittedOverRpcIsStoredInOrder() throws Exception {
        String url = "jdbc:h2:mem:rpc-dialect-order;DB_CLOSE_DELAY=-1";

        try (ServerLauncher.Node node = ServerLauncher.launch(config(url), datasource(url))) {
            String session = login(node);
            VersionId head = seed(node, session, "ordered");

            Version committed = rpc(node, session)
                    .commit("ordered", Branch.DEFAULT, head, renames(6), LOG, null);

            RepositoryHttpClient json = new RepositoryHttpClient(
                    URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
            json.login("admin", "secret");
            List<AbstractOperation> stored = json.getChanges("ordered", head, committed.id());

            assertEquals(6, stored.size(), "the RPC commit stored the wrong number of operations");
            for (int i = 0; i < 6; i++) {
                assertEquals("title-" + i, ((AttributeOperation) stored.get(i)).newValue(),
                        "operation " + i + " was stored out of order after a commit over the RPC dialect — a "
                                + "collection written on this wire is not preserving its sequence, and an "
                                + "operation span that reorders cannot be replayed");
            }
        }
    }

    /** An untokened commit over RPC still lands — the control for the overload, which now carries two methods. */
    @Test
    void anUntokenedCommitOverRpcStillLands() throws Exception {
        String url = "jdbc:h2:mem:rpc-dialect-plain;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);

        try (ServerLauncher.Node node = ServerLauncher.launch(config(url), ds)) {
            String session = login(node);
            VersionId head = seed(node, session, "plain");
            HessianRpcClient rpc = rpc(node, session);

            Version committed = rpc.commit("plain", Branch.DEFAULT, head, retitle("v1"), LOG, null);
            assertNotNull(committed, "the plain six-argument commit did not return a version");
            assertEquals(committed.id(), rpc.headOf("plain", Branch.DEFAULT),
                    "the untokened commit did not become the head");
            assertEquals(0, rows(ds, "commit_tokens"),
                    "an untokened commit wrote a dedup row, so the two overloads have collapsed into one");
        }
    }

    /**
     * The single-call update crosses the RPC dialect, carrying both halves of its answer.
     *
     * <p>Worth its own case because "it comes free with the proxy" is a claim about two things that are easy to get
     * wrong and quiet when they are. {@code HessianSkeleton} dispatches whatever the interface declares, so the
     * method needs no wiring — but its <em>return type</em> does: {@link UpdateSpan} is a new domain type crossing
     * the Hessian type-allowlist, and an unlisted type does not fail loudly, it degrades to a plain
     * {@code HashMap} and surfaces as a {@code ClassCastException} somewhere downstream.
     *
     * <p>Both halves are asserted for the same reason: a span that arrived with its operations and a null head
     * would leave a client unable to advance its base, which is the one thing the pair exists to prevent.
     *
     * <p><b>What this test cannot tell you, and did not.</b> It asserts the answer, and the answer is identical
     * whether the client called the route or composed {@code headOf} + {@code getChanges} locally through the
     * interface default. It passed while {@code HessianRpcClient} had exactly that defect — the round trip was
     * still being paid and nothing here noticed. {@code HessianRpcClientSurfaceTest} is what caught it, by
     * asserting structurally that the stub overrides every method of the interface it stands in for, precisely
     * because an inherited default runs client-side and never reaches the server. Cost is not observable from
     * this end of the wire; that is the reason the structural guard exists and the reason this note does.
     */
    @Test
    void anUpdateOverRpcCarriesTheHeadAndTheSpanTogether() throws Exception {
        String url = "jdbc:h2:mem:rpc-dialect-update;DB_CLOSE_DELAY=-1";

        try (ServerLauncher.Node node = ServerLauncher.launch(config(url), datasource(url))) {
            String session = login(node);
            VersionId base = seed(node, session, "spanned");
            HessianRpcClient rpc = rpc(node, session);
            Version advanced = rpc.commit("spanned", Branch.DEFAULT, base, retitle("v1"), LOG, null);

            UpdateSpan span = rpc.update("spanned", Branch.DEFAULT, base);

            assertEquals(advanced.id(), span.head(),
                    "the update did not report the head over the RPC dialect — a client that cannot learn the "
                            + "version it reached cannot advance its base, which is the whole reason the head and "
                            + "the span travel together");
            assertEquals(1, span.operations().size(),
                    "the update carried no operations, so UpdateSpan crossed this wire hollow");
            assertEquals("v1", ((AttributeOperation) span.operations().get(0)).newValue(),
                    "the operation lost its value crossing the allowlist — an unlisted type degrades to a HashMap "
                            + "rather than failing, so a wrong value here is what that looks like");

            UpdateSpan atHead = rpc.update("spanned", Branch.DEFAULT, advanced.id());
            assertTrue(atHead.isUpToDate(), "a caller already at head was handed operations");
            assertEquals(advanced.id(), atHead.head(), "an up-to-date update must still report the head");
        }
    }

    // ---- helpers ------------------------------------------------------------------------------------------

    private static HessianRpcClient rpc(ServerLauncher.Node node, String session) {
        return new HessianRpcClient(
                URI.create("http://localhost:" + node.hessianPort() + HessianPaths.RPC_PATH),
                HttpClient.newHttpClient()).useSession(session);
    }

    /** Shared through the facade, because {@code share} is a project-management call and not on this route. */
    private static VersionId seed(ServerLauncher.Node node, String session, String projectId) {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(BOOK, "Book"));
        return new VellumHessianClient(URI.create("http://localhost:" + node.hessianPort()),
                HttpClient.newHttpClient()).useSession(session)
                .projects().share(projectId, project, LOG, null, null, null).id();
    }

    private static ChangePackage retitle(String title) {
        return new ChangePackage(List.of(new AttributeOperation(BOOK, "title", null, title)), LOG);
    }

    /** {@code n} distinguishable operations, so order can be asserted rather than only size. */
    private static ChangePackage renames(int n) {
        List<AbstractOperation> operations = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            operations.add(new AttributeOperation(BOOK, "title", null, "title-" + i));
        }
        return new ChangePackage(operations, LOG);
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

    private static int rows(DataSource ds, String table) throws SQLException {
        try (Connection c = ds.getConnection();
             var st = c.prepareStatement("SELECT COUNT(*) FROM " + table);
             var rs = st.executeQuery()) {
            return rs.next() ? rs.getInt(1) : -1;
        }
    }
}
