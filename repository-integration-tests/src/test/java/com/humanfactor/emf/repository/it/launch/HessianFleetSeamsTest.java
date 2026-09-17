package com.humanfactor.emf.repository.it.launch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URI;
import java.net.http.HttpClient;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.server.JdbcAclStore;
import com.humanfactor.emf.repository.transport.hessian.client.VellumHessianClient;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * <b>{@code FleetSeamsTest}'s three shared seams, reached over the Hessian port instead of the JSON one.</b>
 *
 * <p>The seams are below every transport — one {@code JdbcSessionStore}, one {@code JdbcLockStore}, one
 * {@code JdbcCommitTokenStore}, all wired once in {@code ServerLauncher} — so the reasonable inference was that a
 * port fronting the same {@code SecuredRepositoryService} inherits all three. Two of them it does. The third it
 * did not, and not because of anything in the fleet: <b>the idempotency token never left the client.</b>
 *
 * <h2>The defect</h2>
 * {@code RepositoryEndpoint.commit(…, CommitToken)} is a {@code default} method, and {@code HessianRpcClient}
 * inherited it rather than overriding it. A concrete class resolves an inherited default <em>locally</em>, so the
 * call fell through to the six-argument commit on the client's own stack and the token was discarded before any
 * socket was involved. Nothing threw. The commit landed, {@code commit_tokens} stayed empty, and exactly-once
 * (spec §14.3) was silently at-least-once for every caller on this port.
 *
 * <p>Two things kept it hidden. It is invisible to the type system — the method exists, it is public, it returns
 * the right type — and it is invisible to the suite, because no test on this transport had ever passed a
 * {@code CommitToken}: nothing about writing that call looks like reaching for something that is not there. The
 * structural half of the fix is {@code HessianRpcClientSurfaceTest}, which now fails on any inherited default;
 * this is the behavioural half.
 *
 * <p>{@link #aCommitTokenReplayedOnTheSameNodesHessianPortIsRecognisedAsADuplicate} is deliberately single-node
 * so the two halves stay distinguishable: if that case alone fails, the wire is dropping the token; if only the
 * two-node case fails, the token store went back to being node-local.
 */
class HessianFleetSeamsTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");
    private static final ModelElementId BOOK = ModelElementId.fromString("b0");

    private static ServerLauncher.Config config(String jdbcUrl) {
        return ServerLauncher.Config.fromEnvironment(Map.of(
                "VELLUM_REPOSITORY_PORT", "0",
                "VELLUM_ADMIN_PORT", "0",
                "VELLUM_HESSIAN_PORT", "0",
                "VELLUM_USERS", "admin:secret,bob:secret",
                "VELLUM_OPERATORS", "admin",
                "VELLUM_DB_URL", jdbcUrl));
    }

    private static JdbcDataSource datasource(String url) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(url);
        return ds;
    }

    /**
     * A session, minted on the JSON port because this binding deliberately cannot log in — {@code login} carries
     * the throttle and the hashing cost and lives there. Which is the whole reason the session store being shared
     * matters more here than on the JSON port: on a fleet the node that mints the credential is routinely not the
     * node that is asked to honour it.
     */
    private static String login(ServerLauncher.Node node, String user) {
        return new RepositoryHttpClient(
                URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient())
                .login(user, "secret");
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

    private static ChangePackage retitle(String title) {
        return new ChangePackage(List.of(new AttributeOperation(BOOK, "title", null, title)), LOG);
    }

    // ---- §10: one session serves the fleet, not the node that minted it ------------------------------------

    /**
     * A session minted on node A is the credential node B's Hessian port accepts.
     *
     * <p>Every route on this port takes the session as its only credential, so with a node-local session store a
     * load balancer sending the next call to a different node makes it {@code AuthenticationException} — the
     * client would look at an expired-session error and re-login, over and over, on every second request.
     */
    @Test
    void aSessionMintedOnOneNodeAuthenticatesOnAnothersHessianPort() {
        String url = "jdbc:h2:mem:hessian-fleet-sessions;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);

        try (ServerLauncher.Node a = ServerLauncher.launch(config(url), ds);
             ServerLauncher.Node b = ServerLauncher.launch(config(url), ds)) {
            String session = login(a, "admin");
            VersionId base = seed(hessian(a, session), "shared");

            assertEquals(base, hessian(b, session).sync().headOf("shared", Branch.DEFAULT),
                    "node B's Hessian port refused a session node A minted: sessions are node-local, so the "
                            + "credential this transport requires stops working the moment a call is balanced");
        }
    }

    // ---- §7.3, §14.8: the sync lock is fleet-wide over this port too ---------------------------------------

    /**
     * Node A takes the lock over Hessian; node B's Hessian port must refuse it.
     *
     * <p>Two users, not one: the server takes the lock owner from the session and lets a holder re-claim its own
     * lock, so the same user on both nodes would succeed twice whether or not the store is shared — the trap
     * {@code FleetSeamsTest} documents, and it is exactly as easy to fall into here.
     */
    @Test
    void aSyncLockTakenOverHessianOnOneNodeIsHonouredOnAnother() {
        String url = "jdbc:h2:mem:hessian-fleet-locks;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);

        try (ServerLauncher.Node a = ServerLauncher.launch(config(url), ds);
             ServerLauncher.Node b = ServerLauncher.launch(config(url), ds)) {
            VellumHessianClient ca = hessian(a, login(a, "admin"));
            VellumHessianClient cb = hessian(b, login(b, "bob"));
            seed(ca, "shared");
            // Bob needs WRITE to contend at all. Granted through the shared ACL table rather than either node's
            // API, so the grant is not itself a claim about cross-node visibility.
            new JdbcAclStore(ds).put("shared", "bob", Role.WRITER);

            LockToken held = ca.sync().acquireLock("shared", "alice");
            assertNotNull(held, "node A could not take the lock at all, so this proves nothing about node B");

            assertThrows(RuntimeException.class, () -> cb.sync().acquireLock("shared", "bob"),
                    "node B granted a lock node A holds: two Hessian clients each believe they have the same "
                            + "project exclusively");

            ca.sync().releaseLock("shared", held);
            assertNotNull(cb.sync().acquireLock("shared", "bob"),
                    "node B still cannot take the lock after node A released it, so the refusal above was not "
                            + "the lock being honoured — it was the lock being broken");
        }
    }

    // ---- §14.3: exactly-once, which had to reach the wire before it could reach the fleet ------------------

    /**
     * The token reaches the server at all. One node, so a failure here is the wire and nothing else.
     *
     * <p>This is the case that was failing, and it failed as a {@code CommitRejectedException} for a stale base —
     * a client that asked for idempotency being told its retry conflicts, which is the opposite of the answer the
     * token exists to produce.
     */
    @Test
    void aCommitTokenReplayedOnTheSameNodesHessianPortIsRecognisedAsADuplicate() throws Exception {
        String url = "jdbc:h2:mem:hessian-token-wire;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);

        try (ServerLauncher.Node node = ServerLauncher.launch(config(url), ds)) {
            VellumHessianClient c = hessian(node, login(node, "admin"));
            VersionId head = seed(c, "tokened");

            CommitToken token = new CommitToken("t1");
            Version first = c.sync().commit("tokened", Branch.DEFAULT, head, retitle("v1"), LOG, null, token);
            Version replayed = c.sync().commit("tokened", Branch.DEFAULT, head, retitle("v1"), LOG, null, token);

            assertEquals(first.id(), replayed.id(),
                    "the replay was not recognised: the token never left the client, because the overload "
                            + "carrying it is a default method and a skeleton serves declared methods only");
            assertEquals(1, rows(ds, "commit_tokens"),
                    "no row in `commit_tokens` after a tokened commit over this port");
        }
    }

    /**
     * The retry-onto-another-node case the guarantee exists for, over Hessian.
     *
     * <p>Needs both halves: the wire has to carry the token and the store has to be the shared one. With either
     * missing node B tries the commit for real and optimistic concurrency rejects it as stale.
     */
    @Test
    void aCommitTokenReplayedOnAnotherNodesHessianPortIsRecognisedAsADuplicate() throws Exception {
        String url = "jdbc:h2:mem:hessian-fleet-tokens;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);

        try (ServerLauncher.Node a = ServerLauncher.launch(config(url), ds);
             ServerLauncher.Node b = ServerLauncher.launch(config(url), ds)) {
            VellumHessianClient ca = hessian(a, login(a, "admin"));
            VellumHessianClient cb = hessian(b, login(b, "admin"));
            VersionId head = seed(ca, "exactly-once");

            CommitToken token = new CommitToken("retry-me");
            Version first = ca.sync().commit("exactly-once", Branch.DEFAULT, head, retitle("v1"), LOG, null, token);
            assertNotNull(first);

            Version replayed = cb.sync().commit("exactly-once", Branch.DEFAULT, head, retitle("v1"), LOG, null,
                    token);
            assertEquals(first.id(), replayed.id(),
                    "node B did not return the version node A committed under this token: a retry balanced onto "
                            + "another node fails instead of replaying");
            assertEquals(2, versionCount(ds, "exactly-once"),
                    "the store holds more than the share plus one commit, so the replay appended a duplicate "
                            + "even though the client was handed the original version id");
        }
    }

    /**
     * An untokened commit over this port still lands, and writes no token row.
     *
     * <p>Two things it holds down. The dedup table records intent, not traffic — a row per commit rather than a
     * row per client that asked for exactly-once turns an audit aid into unbounded growth. And two methods named
     * {@code commit} now travel this route where one used to, so this is the control for the overload: a plain
     * commit still reaching the plain method is what says the two did not collapse into one.
     */
    @Test
    void anUntokenedCommitOverHessianWritesNoTokenRow() throws Exception {
        String url = "jdbc:h2:mem:hessian-token-none;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);

        try (ServerLauncher.Node node = ServerLauncher.launch(config(url), ds)) {
            VellumHessianClient c = hessian(node, login(node, "admin"));
            VersionId head = seed(c, "untokened");

            Version committed = c.sync().commit("untokened", Branch.DEFAULT, head, retitle("v1"), LOG, null);
            assertEquals(committed.id(), c.sync().headOf("untokened", Branch.DEFAULT),
                    "the plain six-argument commit no longer lands, so adding the overload broke the route");
            assertEquals(0, rows(ds, "commit_tokens"),
                    "an untokened commit wrote a dedup row: the dedup table grows with every commit rather "
                            + "than with every client that asked for exactly-once");
        }
    }

    // ---- helpers -----------------------------------------------------------------------------------------

    private static int rows(DataSource ds, String table) throws SQLException {
        try (Connection c = ds.getConnection();
             var st = c.prepareStatement("SELECT COUNT(*) FROM " + table);
             var rs = st.executeQuery()) {
            return rs.next() ? rs.getInt(1) : -1;
        }
    }

    private static int versionCount(DataSource ds, String projectId) throws SQLException {
        try (Connection c = ds.getConnection();
             var st = c.prepareStatement("SELECT COUNT(*) FROM versions WHERE project = ?")) {
            st.setString(1, projectId);
            try (var rs = st.executeQuery()) {
                return rs.next() ? rs.getInt(1) : -1;
            }
        }
    }
}
