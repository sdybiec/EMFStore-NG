package com.humanfactor.emf.repository.it.tessera;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.config.ConfigSource;
import com.humanfactor.emf.repository.config.VellumConfigKeys;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>A crypto-shred clears the snapshot cache, which is a composition nothing asserted.</b>
 *
 * <h2>The gap, and why every existing test stayed green over it</h2>
 *
 * With encryption at rest on, the database holds ciphertext and a PROD-10 shred destroys the tenant's keys, so
 * the stored bytes become permanently unreadable. **The cache does not hold the stored bytes.** It holds
 * snapshots the codec already decrypted, so a shred that did not reach it would leave a destroyed tenant's
 * plaintext being served from memory — an erasure that erased nothing for as long as the node stayed up.
 *
 * <p>{@code ServerLauncher.shreddingKeyring} exists for precisely this: it wraps the keyring so
 * {@code shred(tenant)} also walks the provider's projects and calls {@code invalidateProject} for each one
 * belonging to that tenant. The wire is there and reads correctly. **Nothing tested it.** The three tests that
 * call {@code shred} drive keyrings directly ({@code DerivedTenantKeyringTest}, {@code FileArchiveSinkTest}),
 * and {@code invalidateProject} is covered by the cache's own unit tests — so deleting the wrapper entirely
 * would leave the keyring tests green, the cache tests green and the encryption tests green, while the one
 * claim that matters quietly stopped holding.
 *
 * <p>That is the shape this repository's ledger calls out as finding defects rather than gaps: both controls
 * are correct, and the question is where one of them <em>reaches</em>. Reach is a property of the composition,
 * so no test of either control can observe it.
 *
 * <h2>What is asserted</h2>
 *
 * The whole chain, through public seams only: a launched node with {@code vellum.encryption.at-rest} on,
 * driven over HTTP until the cache holds something, then shredded through {@code AdminControlApi.deleteTenant}
 * — the operator route a real erasure takes — with {@code Node.cacheStats()} read before and after. The
 * before-reading is what makes the after-reading mean anything: a cache that was empty all along would satisfy
 * the second assertion by itself.
 */
class ACryptoShredReachesTheSnapshotCacheTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.ofEpochSecond(1), "shared");
    private static final String P = "lib";
    private static final String TENANT = "default"; // unmapped projects fall here, per SingleTenantResolver
    private static final int RELEASES = 3;
    private static final int PER_RELEASE = 3;

    @Test
    void aShredDropsTheTenantsDecryptedSnapshotsFromTheCache() {
        try (ServerLauncher.Node node = ServerLauncher.launch(encryptedNode())) {
            RepositoryHttpClient admin = login(node);
            VersionId base = admin.share(P, catalogue(), LOG);
            touch(admin, base);
            admin.checkout(P, Branch.DEFAULT); // a read, so the cache holds this project's snapshot

            assertNotNull(node.cacheStats(), "the cache must be in the read path, or this test asserts nothing");
            int held = node.cacheStats().entries();
            assertTrue(held > 0,
                    "the cache holds nothing before the shred, so the assertion after it would pass against a "
                            + "node that never cached anything. This is the half that makes the other half mean "
                            + "something");

            SessionId operator = node.sessions().login(
                    new com.humanfactor.emf.repository.security.Credentials("admin", "admin")).id();
            node.admin().deleteTenant(operator, TENANT, TENANT);

            assertEquals(0, node.cacheStats().entries(),
                    "a crypto-shred left " + node.cacheStats().entries() + " cached entr(ies) for the shredded "
                            + "tenant. The database is now unreadable and the cache is still serving the "
                            + "plaintext it decrypted earlier -- an erasure that erases nothing until the node "
                            + "restarts. ServerLauncher.shreddingKeyring is the wire that must reach the cache");
        }
    }

    // ---- fixture ---------------------------------------------------------------------------------------------

    /** A node encrypting at rest: a datasource (required for it), a keyring master, and the cache at default. */
    private static ServerLauncher.Config encryptedNode() {
        return ServerLauncher.Config.from(com.humanfactor.emf.repository.config.Config.of(
                ConfigSource.map(Map.of(
                        "vellum.repository.port", "0",
                        "vellum.admin.port", "0",
                        "vellum.users", "admin:admin",
                        VellumConfigKeys.OPERATORS, "admin",
                        VellumConfigKeys.DB_URL, "jdbc:h2:mem:shred-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1",
                        VellumConfigKeys.ENCRYPTION_AT_REST, "true",
                        VellumConfigKeys.KEYRING_MASTER, "a-master-secret-for-this-test-only",
                        VellumConfigKeys.TENANTS, TENANT,
                        VellumConfigKeys.SNAPSHOT_INTERVAL, "1"))));
    }

    private static RepositoryHttpClient login(ServerLauncher.Node node) {
        RepositoryHttpClient client = new RepositoryHttpClient(
                URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
        client.login("admin", "admin");
        return client;
    }

    private void touch(RepositoryHttpClient client, VersionId base) {
        LogMessage log = new LogMessage("admin", Instant.ofEpochSecond(2), "touch");
        client.commit(P, Branch.DEFAULT, base,
                new ChangePackage(List.of(
                        new AttributeOperation(id("r0-t0"), "title", null, "touched")), log),
                log);
    }

    private static Project catalogue() {
        InMemoryProject project = new InMemoryProject();
        ModelElement catalogue = ModelElement.create(id("catalogue"), "Catalogue");
        project.addElement(catalogue);
        for (int r = 0; r < RELEASES; r++) {
            ModelElementId releaseId = id("release-" + r);
            ModelElement release = ModelElement.create(releaseId, "Release");
            project.addElement(release);
            catalogue.references("releases").add(releaseId);
            for (int t = 0; t < PER_RELEASE; t++) {
                ModelElementId trackId = id("r" + r + "-t" + t);
                ModelElement track = ModelElement.create(trackId, "Track");
                track.setAttribute("title", "track " + t + " of release " + r);
                project.addElement(track);
                release.references("contains").add(trackId);
            }
        }
        return project;
    }

    private static ModelElementId id(String value) {
        return ModelElementId.fromString(value);
    }
}
