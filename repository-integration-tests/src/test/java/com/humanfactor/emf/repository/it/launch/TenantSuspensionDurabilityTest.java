package com.humanfactor.emf.repository.it.launch;

import com.humanfactor.emf.repository.api.admin.TenantStatus;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * <b>A tenant suspension has to outlive the process and be seen by every node</b> (PROD-10).
 *
 * <p>{@code TenantLifecycle} kept status in a {@code ConcurrentHashMap} field, which gave the two halves of one
 * lifecycle different durability. The dramatic half was right: a crypto-shred survives a restart because its
 * salt tombstone does, and {@code CryptoShredTest} proves exactly that. The quiet half was not — a suspension
 * lived in one node's heap, so it lapsed the next time that node bounced and was never visible to any other node
 * in the fleet.
 *
 * <p>That is not a cosmetic gap. <b>Suspend is a containment action</b> — an operator reaches for it when a
 * tenant must stop writing <em>now</em>: a billing stop, a compromised credential, a regulator's instruction.
 * "Applied to whichever node served the admin call, until that node restarts" is not containment. The other
 * nodes accepted writes throughout, and the one that honoured it forgot on the next deploy.
 *
 * <p><b>Why nothing caught it.</b> Every existing test suspends and asserts on <em>the same node object</em>,
 * within one process. In that topology the map is indistinguishable from a durable, shared store: it is the
 * whole fleet, and it never restarts. The two conditions under which the field is wrong — a second node, and a
 * restart — are precisely the two conditions no test created. So the tests were not weak about suspension; they
 * were complete about a system with one node that never stops.
 *
 * <p>Each test here pairs the failure with its control, because "the write was refused" is a claim that passes
 * for boring reasons — a node that cannot serve any write at all refuses a suspended tenant's write too.
 */
class TenantSuspensionDurabilityTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");
    private static final ModelElementId BOOK = ModelElementId.fromString("b0");
    private static final String MASTER = "test-master-secret-do-not-reuse";

    private static ServerLauncher.Config config(String jdbcUrl) {
        Map<String, String> env = new LinkedHashMap<>(Map.of(
                "VELLUM_REPOSITORY_PORT", "0",
                "VELLUM_ADMIN_PORT", "0",
                "VELLUM_USERS", "admin:secret",
                "VELLUM_OPERATORS", "admin",
                "VELLUM_DB_URL", jdbcUrl,
                "VELLUM_KEYRING_MASTER", MASTER,
                "VELLUM_TENANTS", "acme",
                "VELLUM_GOVERNANCE_PROJECT_TENANTS", "acmeDocs=acme"));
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

    private static SessionId operator(ServerLauncher.Node node) {
        return node.sessions().login(new Credentials("admin", "secret")).id();
    }

    private static VersionId seed(ServerLauncher.Node node) {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(BOOK, "Book"));
        return client(node).share("acmeDocs", project, LOG);
    }

    private static ChangePackage retitle(String title) {
        return new ChangePackage(List.of(new AttributeOperation(BOOK, "title", null, title)), LOG);
    }

    // ---- the suspension outlives the process --------------------------------------------------------------

    /**
     * Suspend, restart, and the write is still refused. With the in-heap map the restarted node came up with an
     * empty status table, provisioned {@code acme} ACTIVE from {@code vellum.tenants}, and accepted the write —
     * the suspension was undone by the deploy that happened to follow it, silently and with no audit record of
     * anything being lifted.
     */
    @Test
    void aSuspensionSurvivesARestart() throws Exception {
        String url = "jdbc:h2:mem:tenant-suspend-restart;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);
        VersionId head;

        try (ServerLauncher.Node node = ServerLauncher.launch(config(url), ds)) {
            head = seed(node);
            node.admin().suspendTenant(operator(node), "acme");
        }

        try (ServerLauncher.Node restarted = ServerLauncher.launch(config(url), ds)) {
            assertEquals(TenantStatus.SUSPENDED, restarted.admin().tenantStatus(operator(restarted), "acme"),
                    "the restarted node reports the tenant ACTIVE: status lives in the node's heap, so the "
                            + "restart re-provisioned it from vellum.tenants and lifted the suspension");
            RepositoryHttpClient c = client(restarted);
            assertNotNull(c.checkout("acmeDocs", Branch.DEFAULT),
                    "suspend is 'block writes, keep data'; the read should still be served after a restart");
            assertThrows(RuntimeException.class,
                    () -> c.commit("acmeDocs", Branch.DEFAULT, head, retitle("after"), LOG),
                    "a write to a suspended tenant was accepted after a restart");
        }
    }

    /**
     * The control for the test above. Without the suspend, the very same restart leaves the project writable —
     * so the refusal above is the suspension being honoured, not a restarted node that cannot commit at all.
     */
    @Test
    void withoutTheSuspendTheSameRestartLeavesTheTenantWritable() throws Exception {
        String url = "jdbc:h2:mem:tenant-nosuspend-restart;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);
        VersionId head;

        try (ServerLauncher.Node node = ServerLauncher.launch(config(url), ds)) {
            head = seed(node);
        }
        try (ServerLauncher.Node restarted = ServerLauncher.launch(config(url), ds)) {
            assertEquals(TenantStatus.ACTIVE, restarted.admin().tenantStatus(operator(restarted), "acme"));
            assertNotNull(client(restarted).commit("acmeDocs", Branch.DEFAULT, head, retitle("after"), LOG),
                    "a never-suspended tenant cannot be written to after a restart, so the restart itself "
                            + "breaks commits and the durability test above proves nothing about suspension");
        }
    }

    /** A resume is durable too — otherwise recovery from a containment action needs a node that never bounces. */
    @Test
    void aResumeSurvivesARestart() throws Exception {
        String url = "jdbc:h2:mem:tenant-resume-restart;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);
        VersionId head;

        try (ServerLauncher.Node node = ServerLauncher.launch(config(url), ds)) {
            head = seed(node);
            SessionId sid = operator(node);
            node.admin().suspendTenant(sid, "acme");
            node.admin().resumeTenant(sid, "acme");
        }
        try (ServerLauncher.Node restarted = ServerLauncher.launch(config(url), ds)) {
            assertEquals(TenantStatus.ACTIVE, restarted.admin().tenantStatus(operator(restarted), "acme"));
            assertNotNull(client(restarted).commit("acmeDocs", Branch.DEFAULT, head, retitle("after"), LOG),
                    "a resumed tenant is still refusing writes after a restart: the durable store records the "
                            + "suspension but not its release, which strands the tenant read-only");
        }
    }

    // ---- the suspension is fleet-wide ---------------------------------------------------------------------

    /**
     * Suspend on node A; node B must refuse the write. This is the shape the gap actually takes in production:
     * an operator suspends a tenant, one node of several honours it, and the load balancer keeps handing writes
     * to the others. Nothing reports a problem — each node is behaving exactly as its own state says it should.
     */
    @Test
    void aSuspensionOnOneNodeIsHonouredOnAnother() throws Exception {
        String url = "jdbc:h2:mem:tenant-suspend-fleet;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);

        try (ServerLauncher.Node a = ServerLauncher.launch(config(url), ds);
             ServerLauncher.Node b = ServerLauncher.launch(config(url), ds)) {
            VersionId head = seed(a);
            RepositoryHttpClient cb = client(b);
            // Node B can write before the suspend, so the refusal below is a change of state and not node B
            // never having been able to serve this project.
            VersionId afterB = cb.commit("acmeDocs", Branch.DEFAULT, head, retitle("from-b"), LOG);
            assertNotNull(afterB);

            a.admin().suspendTenant(operator(a), "acme");

            assertEquals(TenantStatus.SUSPENDED, b.admin().tenantStatus(operator(b), "acme"),
                    "node B still reports the tenant ACTIVE after node A suspended it");
            assertThrows(RuntimeException.class,
                    () -> cb.commit("acmeDocs", Branch.DEFAULT, afterB, retitle("after"), LOG),
                    "node B accepted a write to a tenant node A suspended: the status is node-local, so a "
                            + "suspend applies only to whichever node served the admin call");

            a.admin().resumeTenant(operator(a), "acme");
            assertNotNull(cb.commit("acmeDocs", Branch.DEFAULT, afterB, retitle("after"), LOG),
                    "node B still refuses the write after node A resumed the tenant, so the refusal above was "
                            + "not the suspension being honoured");
        }
    }

    // ---- the row is really in the database ----------------------------------------------------------------

    /**
     * The status is in {@code tenant_status}, not merely consistent between two objects that happen to share a
     * process. Same reasoning as the {@code locks} and {@code commit_tokens} probes in {@code FleetSeamsTest}:
     * agreement can come from a shared heap, a row cannot.
     */
    @Test
    void theStatusIsARowInTheDatabase() throws Exception {
        String url = "jdbc:h2:mem:tenant-status-row;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url), ds)) {
            assertEquals("ACTIVE", statusRow(ds, "acme"),
                    "no ACTIVE row in `tenant_status` after provisioning: the status is in this node's heap");
            node.admin().suspendTenant(operator(node), "acme");
            assertEquals("SUSPENDED", statusRow(ds, "acme"),
                    "the suspend did not reach the table, so it cannot outlive this process or reach any "
                            + "other node");
        }
    }

    private static String statusRow(JdbcDataSource ds, String tenant) throws SQLException {
        try (Connection c = ds.getConnection();
             var st = c.prepareStatement("SELECT status FROM tenant_status WHERE tenant = ?")) {
            st.setString(1, tenant);
            try (var rs = st.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }
}
