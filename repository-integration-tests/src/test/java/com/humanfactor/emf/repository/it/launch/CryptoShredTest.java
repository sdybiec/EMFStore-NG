package com.humanfactor.emf.repository.it.launch;

import com.humanfactor.emf.repository.api.admin.AuditEvent;
import com.humanfactor.emf.repository.api.admin.TenantStatus;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.change.ChangePackage;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Crypto-shred delete (PROD-10), end to end through the composition root.</b>
 *
 * <p>PROD-10's headline is that Vellum erases a tenant by destroying its keys rather than by rewriting an
 * append-only log. That argument has three load-bearing parts, and the row was ticked while none of them was
 * installed: nothing built a keyring, nothing sealed anything with a tenant key, and {@code TenantLifecycle}
 * had no caller — so "delete" was a status field and an audit record.
 *
 * <p>These tests assert the parts that make the claim true rather than the claim itself:
 *
 * <ol>
 *   <li>the stored bytes are <b>ciphertext</b> — a shred that destroys the key to plaintext data erases
 *       nothing;</li>
 *   <li>after the shred the history is <b>unreadable</b>, and the failure is the tenant's key being gone
 *       rather than some incidental error;</li>
 *   <li>it <b>stays</b> unreadable after a restart — the property every keyring in this repository lacked,
 *       because a key held in a map is destroyed by a reboot and a shred lasts until the next one;</li>
 *   <li>and it stays unreadable <b>to a node holding the master secret</b>, which is what distinguishes a
 *       destroyed key from a key someone can still derive.</li>
 * </ol>
 *
 * <p>The fourth is the one worth stating twice. Deriving tenant keys from a master secret alone would make
 * them durable and make the shred a fiction: the operator who holds the master could reconstruct what was
 * supposedly destroyed. Dropping the salt from the derivation is caught by
 * {@link #aCryptoShredMakesTheTenantsHistoryUnreadable}, which then finds the history still readable after the
 * delete, because destroying a salt nothing derives from changes no key.
 *
 * <p><b>What the restart test does and does not prove.</b> It proves the shred outlived the process that
 * performed it. It does <em>not</em> on its own distinguish "the key was destroyed" from "the salt was lost",
 * since a freshly minted random salt also yields unreadable ciphertext — which is why
 * {@link #aShreddedTenantIsNotResurrectedByRelistingIt} exists: the tombstone's specific job is to stop a
 * deleted tenant coming back as a live, empty one, and that is a different failure from unreadable data.
 */
class CryptoShredTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");
    private static final String MASTER = "test-master-secret-do-not-reuse";

    private static ServerLauncher.Config config(String jdbcUrl, Map<String, String> extra) {
        Map<String, String> env = new LinkedHashMap<>(Map.of(
                "VELLUM_REPOSITORY_PORT", "0",
                "VELLUM_ADMIN_PORT", "0",
                "VELLUM_USERS", "admin:secret",
                "VELLUM_OPERATORS", "admin",
                "VELLUM_DB_URL", jdbcUrl,
                "VELLUM_KEYRING_MASTER", MASTER,
                "VELLUM_ENCRYPTION_AT_REST", "true",
                "VELLUM_TENANTS", "acme",
                "VELLUM_GOVERNANCE_PROJECT_TENANTS", "acmeDocs=acme"));
        env.putAll(extra);
        return ServerLauncher.Config.fromEnvironment(env);
    }

    private static JdbcDataSource datasource(String url) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(url);
        return ds;
    }

    private static RepositoryHttpClient client(ServerLauncher.Node node) {
        return new RepositoryHttpClient(
                URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
    }

    private static SessionId operator(ServerLauncher.Node node) {
        return node.sessions().login(new Credentials("admin", "secret")).id();
    }

    /** Shares a project owned by tenant {@code acme} and commits once, so it has history to erase. */
    private static void seed(ServerLauncher.Node node) {
        RepositoryHttpClient c = client(node);
        c.login("admin", "secret");
        InMemoryProject project = new InMemoryProject();
        ModelElementId book = ModelElementId.fromString("b0");
        project.addElement(ModelElement.create(book, "Book"));
        VersionId head = c.share("acmeDocs", project, LOG);
        c.commit("acmeDocs", Branch.DEFAULT, head,
                new ChangePackage(List.of(new AttributeOperation(book, "title", null, "confidential")), LOG), LOG);
    }

    // ---- 1: the store holds ciphertext -------------------------------------------------------------------

    /**
     * The committed attribute value must not appear in the {@code versions} table. Without this the rest of
     * this class proves nothing: destroying a key to plaintext data erases nothing at all, and every other
     * assertion here would pass just as well against a store that never encrypted anything.
     */
    @Test
    void encryptionAtRestPutsCiphertextInTheStore() throws Exception {
        String url = "jdbc:h2:mem:shred-ciphertext;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of()), ds)) {
            seed(node);
            assertFalse(storedBytesContain(ds, "confidential"),
                    "the committed value is readable in the versions table: the store is holding plaintext, so "
                            + "destroying the tenant key would erase nothing");
        }
    }

    /** The control for the test above: without encryption the value IS findable, so the probe can see. */
    @Test
    void withoutEncryptionTheSameProbeFindsThePlaintext() throws Exception {
        String url = "jdbc:h2:mem:shred-plaintext;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);
        try (ServerLauncher.Node node = ServerLauncher.launch(
                config(url, Map.of("VELLUM_ENCRYPTION_AT_REST", "false")), ds)) {
            seed(node);
            assertTrue(storedBytesContain(ds, "confidential"),
                    "the probe cannot find a known plaintext value even with encryption off, so it is not "
                            + "capable of detecting plaintext and the ciphertext assertion above is vacuous");
        }
    }

    // ---- 2 + 3: the shred erases, and stays erased --------------------------------------------------------

    /**
     * Delete the tenant, then try to read its history. The read must fail because the key is gone.
     *
     * <p>Note what is <em>not</em> asserted: that the rows disappeared. They are still there, byte for byte —
     * that is the whole design. An append-only log is not rewritten to erase a tenant; the ciphertext is left
     * in place and the key to it destroyed.
     */
    @Test
    void aCryptoShredMakesTheTenantsHistoryUnreadable() throws Exception {
        String url = "jdbc:h2:mem:shred-erases;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of()), ds)) {
            seed(node);
            RepositoryHttpClient reader = client(node);
            reader.login("admin", "secret");
            assertNotNull(reader.checkout("acmeDocs", Branch.DEFAULT), "the project should read before a shred");

            SessionId sid = operator(node);
            assertEquals(TenantStatus.ACTIVE, node.admin().tenantStatus(sid, "acme"));
            node.admin().deleteTenant(sid, "acme", "acme");
            assertEquals(TenantStatus.DELETED, node.admin().tenantStatus(sid, "acme"));

            assertTrue(rowsFor(ds, "acmeDocs") > 0,
                    "the version rows were removed: this is supposed to erase by destroying the key, not by "
                            + "rewriting the append-only log");
            assertThrows(RuntimeException.class, () -> reader.checkout("acmeDocs", Branch.DEFAULT),
                    "the history is still readable after the tenant was crypto-shredded");
        }
    }

    /**
     * <b>The load-bearing test.</b> A fresh node, same database, same master secret — and the shredded
     * tenant's history is still unreadable, while an unshredded tenant on the same node reads fine.
     *
     * <p>Both halves matter. The first says the shred outlived the process that performed it, which no
     * map-backed keyring could manage. The second says the restart itself did not simply break decryption for
     * everyone, which is the failure mode a derived-key scheme exists to avoid and which would otherwise make
     * the first half pass for entirely the wrong reason.
     */
    @Test
    void aShredSurvivesARestartEvenWithTheMasterSecret() throws Exception {
        String url = "jdbc:h2:mem:shred-restart;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);
        Map<String, String> twoTenants = Map.of(
                "VELLUM_TENANTS", "acme,euCo",
                "VELLUM_GOVERNANCE_PROJECT_TENANTS", "acmeDocs=acme,euCoDocs=euCo");

        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, twoTenants), ds)) {
            seed(node);
            RepositoryHttpClient c = client(node);
            c.login("admin", "secret");
            InMemoryProject other = new InMemoryProject();
            other.addElement(ModelElement.create(ModelElementId.fromString("e0"), "Note"));
            c.share("euCoDocs", other, LOG);

            node.admin().deleteTenant(operator(node), "acme", "acme");
        }

        // A new node over the same store, with the same master secret in hand.
        try (ServerLauncher.Node restarted = ServerLauncher.launch(config(url, twoTenants), ds)) {
            RepositoryHttpClient c = client(restarted);
            c.login("admin", "secret");

            assertNotNull(c.checkout("euCoDocs", Branch.DEFAULT),
                    "the surviving tenant is unreadable after a restart: the derived keys are not stable, so "
                            + "the shredded tenant's unreadability below proves nothing about the shred");
            assertThrows(RuntimeException.class, () -> c.checkout("acmeDocs", Branch.DEFAULT),
                    "the shredded tenant became readable again after a restart — the master secret was enough "
                            + "to re-derive a key that was supposed to be destroyed");
        }
    }

    /**
     * A shredded tenant listed in {@code vellum.tenants} is not provisioned again on the next boot.
     *
     * <p>This is what the tombstone row buys, and it is not covered by "the data is still unreadable": deleting
     * the salt row outright would leave a shredded tenant indistinguishable from a new one, so the next boot
     * would mint a fresh salt and present a working, empty ACTIVE tenant sitting on top of history nothing can
     * open. To an operator that reads as the delete having half-failed; to a write it is a crash inside the
     * cipher. The tenant must come back deleted or not at all.
     */
    @Test
    void aShreddedTenantIsNotResurrectedByRelistingIt() throws Exception {
        String url = "jdbc:h2:mem:shred-tombstone;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of()), ds)) {
            seed(node);
            node.admin().deleteTenant(operator(node), "acme", "acme");
        }
        // Same config, so `acme` is still listed in vellum.tenants and would be provisioned again.
        try (ServerLauncher.Node restarted = ServerLauncher.launch(config(url, Map.of()), ds)) {
            SessionId sid = operator(restarted);
            assertNull(restarted.admin().tenantStatus(sid, "acme"),
                    "a crypto-shredded tenant was provisioned ACTIVE again on the next boot, over history its "
                            + "key can no longer open");
            assertTrue(restarted.admin().recentAudit(sid, 50).stream()
                            .anyMatch(e -> "tenant-provision-refused".equals(e.action())),
                    "the refusal was not audited, so nothing records why the tenant is absent");
        }
    }

    /** The shred is refused while the tenant is under legal hold, and audited either way. */
    @Test
    void aLegalHoldRefusesTheShredAndTheAttemptIsAudited() throws Exception {
        String url = "jdbc:h2:mem:shred-hold;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of()), ds)) {
            seed(node);
            SessionId sid = operator(node);
            node.admin().placeLegalHold(sid, "acme");

            assertThrows(IllegalStateException.class, () -> node.admin().deleteTenant(sid, "acme", "acme"),
                    "a tenant under legal hold was crypto-shredded");
            assertEquals(TenantStatus.ACTIVE, node.admin().tenantStatus(sid, "acme"));
            assertNotNull(client(node).login("admin", "secret"));

            node.admin().releaseLegalHold(sid, "acme");
            node.admin().deleteTenant(sid, "acme", "acme");
            assertEquals(TenantStatus.DELETED, node.admin().tenantStatus(sid, "acme"));

            List<String> actions = node.admin().recentAudit(sid, 50).stream().map(AuditEvent::action).toList();
            assertTrue(actions.contains("legal-hold-place"), actions.toString());
            assertTrue(actions.contains("tenant-delete"), actions.toString());
        }
    }

    /** Delete demands the tenant id back as confirmation, because it cannot be undone. */
    @Test
    void deleteRefusesWithoutTheIrreversibilityConfirmation() throws Exception {
        String url = "jdbc:h2:mem:shred-confirm;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of()), ds)) {
            SessionId sid = operator(node);
            assertThrows(IllegalArgumentException.class, () -> node.admin().deleteTenant(sid, "acme", "yes"));
            assertEquals(TenantStatus.ACTIVE, node.admin().tenantStatus(sid, "acme"));
        }
    }

    // ---- 4: suspend actually blocks writes ---------------------------------------------------------------

    /**
     * PROD-10's other acceptance bullet: a suspended tenant's projects refuse writes and still serve reads.
     * {@code TenantLifecycle.requireWritable} and {@code TenantNotWritableException} both existed, both were
     * named in the row, and the guard had no caller anywhere in the tree.
     */
    @Test
    void suspendingATenantBlocksWritesAndStillServesReads() throws Exception {
        String url = "jdbc:h2:mem:shred-suspend;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of()), ds)) {
            seed(node);
            SessionId sid = operator(node);
            RepositoryHttpClient c = client(node);
            c.login("admin", "secret");
            VersionId head = c.checkout("acmeDocs", Branch.DEFAULT).version();

            node.admin().suspendTenant(sid, "acme");
            assertNotNull(c.checkout("acmeDocs", Branch.DEFAULT),
                    "suspend is documented as 'block writes, keep data'; the read should still be served");
            assertThrows(RuntimeException.class, () -> c.commit("acmeDocs", Branch.DEFAULT, head,
                            new ChangePackage(List.of(new AttributeOperation(
                                    ModelElementId.fromString("b0"), "title", null, "after")), LOG), LOG),
                    "a commit to a suspended tenant's project was accepted");

            node.admin().resumeTenant(sid, "acme");
            assertNotNull(c.commit("acmeDocs", Branch.DEFAULT, head,
                    new ChangePackage(List.of(new AttributeOperation(
                            ModelElementId.fromString("b0"), "title", null, "after")), LOG), LOG),
                    "resume did not restore writes");
        }
    }

    // ---- boot-time refusals ------------------------------------------------------------------------------

    /** Encryption without a master secret is refused at boot, by name, rather than silently doing nothing. */
    @Test
    void encryptionAtRestWithoutAMasterSecretIsRefusedAtBoot() {
        String url = "jdbc:h2:mem:shred-nomaster;DB_CLOSE_DELAY=-1";
        Map<String, String> env = new LinkedHashMap<>(Map.of(
                "VELLUM_REPOSITORY_PORT", "0", "VELLUM_ADMIN_PORT", "0",
                "VELLUM_USERS", "admin:secret", "VELLUM_DB_URL", url,
                "VELLUM_ENCRYPTION_AT_REST", "true"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> ServerLauncher.launch(ServerLauncher.Config.fromEnvironment(env), datasource(url)));
        assertTrue(e.getMessage().contains("vellum.keyring.master"), e.getMessage());
    }

    /** ...and on an in-memory node, where there is nothing at rest to encrypt. */
    @Test
    void encryptionAtRestWithoutADatasourceIsRefusedAtBoot() {
        Map<String, String> env = new LinkedHashMap<>(Map.of(
                "VELLUM_REPOSITORY_PORT", "0", "VELLUM_ADMIN_PORT", "0",
                "VELLUM_USERS", "admin:secret",
                "VELLUM_KEYRING_MASTER", MASTER,
                "VELLUM_ENCRYPTION_AT_REST", "true"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> ServerLauncher.launch(ServerLauncher.Config.fromEnvironment(env)));
        assertTrue(e.getMessage().contains("requires a datasource"), e.getMessage());
    }

    // ---- helpers -----------------------------------------------------------------------------------------

    /** Whether {@code needle} appears in any stored version blob — the plaintext probe. */
    private static boolean storedBytesContain(JdbcDataSource ds, String needle) throws SQLException {
        byte[] target = needle.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try (Connection c = ds.getConnection();
             var st = c.prepareStatement("SELECT data FROM versions");
             var rs = st.executeQuery()) {
            while (rs.next()) {
                byte[] blob = rs.getBytes(1);
                if (blob != null && indexOf(blob, target) >= 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int rowsFor(JdbcDataSource ds, String projectId) throws SQLException {
        try (Connection c = ds.getConnection();
             var st = c.prepareStatement("SELECT COUNT(*) FROM versions WHERE project = ?")) {
            st.setString(1, projectId);
            try (var rs = st.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }
}
