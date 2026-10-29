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
import static org.junit.jupiter.api.Assertions.assertThrows;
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
    private static final String ACME_PROJECT = "acmeLib";
    private static final String EUCO_PROJECT = "euCoLib";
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

    /**
     * <b>A shred evicts the shredded tenant's snapshots and nobody else's — which the test above cannot see.</b>
     *
     * <h2>Why one tenant is not enough</h2>
     *
     * The test above asserts the cache reaches zero, on a node with one tenant. <b>A cache that evicted
     * everything on any shred would pass it</b>, and so would a cache whose project-to-tenant answer was a
     * constant. Both are wrong in ways that matter in opposite directions, and one of them is the failure the
     * test above exists to prevent, surviving in a shape it cannot detect.
     *
     * <p>The resolver that decides this is the one {@code ServerLauncher.shreddingKeyring} is built with: its
     * {@code shred} walks {@code provider.projectIds()} and invalidates each project whose tenant matches. It
     * is passed as a constructor argument rather than through the single field the launcher's two
     * {@code with*} setters now share, so the guard added for those does not cover it.
     *
     * <p><b>This paragraph first named the wrong consumer, and the injection said so.</b> It attributed the
     * eviction to the resolver {@code CachingProviderFactory.assemble} is given; substituting that one changes
     * nothing here, because the factory uses its {@code tenantOf} for exactly one thing —
     * {@code vellum.cache.disabled-tenants} — and this node sets no disabled tenants. Six consumers take this
     * boundary and they do not do the same work with it; naming one without checking is how a test ends up
     * describing a wire it does not touch.
     *
     * <h2>The two failures, and which assertion catches which — measured, both ways</h2>
     *
     * <ul>
     *   <li><b>A resolver that over-claims</b> (every project is {@code acme}'s): shredding {@code acme} drops
     *       {@code euCo}'s snapshots too. Caught here by the surviving-entries assertion — a live tenant paying
     *       a cold cache for someone else's erasure, which is still a lie about whose data was touched. The
     *       single-tenant test above <em>also</em> reddens under this one, for its own reason.</li>
     *   <li><b>A resolver that under-claims</b> (nothing is {@code acme}'s): shredding {@code acme} evicts
     *       nothing, and the project whose key was just destroyed is <b>still served from memory</b>. Caught
     *       here by the unreadable assertion, and <b>the single-tenant test above stays green</b> — because its
     *       one tenant is the constant the broken resolver returns. That asymmetry, confirmed by running both
     *       injections, is this test's reason for existing.</li>
     * </ul>
     */
    @Test
    void aShredEvictsTheShreddedTenantsSnapshotsAndLeavesTheOtherTenantsAlone() {
        try (ServerLauncher.Node node = ServerLauncher.launch(twoTenantNode())) {
            RepositoryHttpClient admin = login(node);
            for (String project : new String[] {ACME_PROJECT, EUCO_PROJECT}) {
                touch(admin, project, admin.share(project, catalogue(), LOG));
                admin.checkout(project, Branch.DEFAULT); // a read, so this project's snapshot is cached
            }

            assertNotNull(node.cacheStats(), "the cache must be in the read path, or this test asserts nothing");
            int both = node.cacheStats().entries();
            assertTrue(both > 1,
                    "the two projects between them left " + both + " cached entr(ies), so this test cannot "
                            + "distinguish one tenant's eviction from the other's. Both halves below would be "
                            + "satisfiable by an empty cache");

            SessionId operator = node.sessions().login(
                    new com.humanfactor.emf.repository.security.Credentials("admin", "admin")).id();
            node.admin().deleteTenant(operator, "acme", "acme");

            assertTrue(node.cacheStats().entries() > 0,
                    "shredding acme emptied the cache, and euCo's project was never acme's to erase. The "
                            + "resolver ServerLauncher.shreddingKeyring walks the project list with is "
                            + "answering for projects it does not own: one tenant's erasure is throwing away "
                            + "another tenant's working set, and the audit trail says acme was shredded");

            assertThrows(RuntimeException.class, () -> login(node).checkout(ACME_PROJECT, Branch.DEFAULT),
                    "acme's key is destroyed and its project still reads, so the read is being served from the "
                            + "snapshot cache -- decrypted plaintext outliving the erasure that was supposed to "
                            + "end it. The single-tenant test above cannot see this: it passes whenever the "
                            + "cache empties for any reason");

            assertNotNull(login(node).checkout(EUCO_PROJECT, Branch.DEFAULT),
                    "euCo's project stopped reading after acme was shredded, so the shred reached a keyring "
                            + "entry that was not acme's -- the same disagreement as the first assertion, one "
                            + "layer down in the keyring rather than the cache");
        }
    }

    /**
     * <b>{@code vellum.cache.disabled-tenants} is the one thing the caching factory's resolver decides, and
     * nothing asserted it on a launched node.</b>
     *
     * <h2>Found by an injection that changed nothing</h2>
     *
     * Substituting the resolver {@code CachingProviderFactory.assemble} is handed left both tests above green,
     * which is how its actual job came to light: the factory uses {@code tenantOf} for exactly one purpose, the
     * cache policy that keeps a listed tenant's snapshots out of memory. With no disabled tenants configured
     * the argument is unused, so no amount of shredding can exercise it.
     *
     * <p>{@code CachingProviderFactoryTest.disabledTenantsBypassTheCache} covers the policy — by calling
     * {@code assemble} with a {@code tenantOf} of its own, so it is green whether or not the launcher hands the
     * factory the real one. That is the shape this session has closed six times.
     *
     * <h2>What is asserted, and why the excluded tenant is the interesting half</h2>
     *
     * An operator lists a tenant here because its plaintext must not sit in a shared heap — the same reason
     * they turn on encryption at rest. If the key reaches the factory but the <em>resolver</em> does not, every
     * read of that tenant is cached exactly as before and nothing says so: the control is configured, the
     * dashboard shows a cache, and the excluded tenant is in it. So the assertion is that reading the excluded
     * project leaves the cache where it was, with the permitted project's read as the control that the cache
     * works at all.
     */
    @Test
    void anExcludedTenantsReadsAreNotCached() {
        try (ServerLauncher.Node node = ServerLauncher.launch(cacheExcluding("acme"))) {
            RepositoryHttpClient admin = login(node);
            assertNotNull(node.cacheStats(), "the cache must be in the read path, or this test asserts nothing");

            // The excluded tenant first and alone, so no other tenant's entries can be mistaken for its own:
            // the first draft of this test seeded both and read the total afterwards, which is euCo's commit
            // counted as acme's cache entry. Ordered per tenant, every reading is attributable.
            touch(admin, ACME_PROJECT, admin.share(ACME_PROJECT, catalogue(), LOG));
            admin.checkout(ACME_PROJECT, Branch.DEFAULT);
            int afterExcluded = node.cacheStats().entries();
            assertEquals(0, afterExcluded,
                    "vellum.cache.disabled-tenants names acme, and sharing, committing and reading acme's "
                            + "project left " + afterExcluded + " entr(ies) in the snapshot cache. The key "
                            + "reached the factory and the project-to-tenant resolver did not, so the tenant an "
                            + "operator excluded from shared memory is in shared memory -- with a configured "
                            + "control, no error, and a cache hit ratio that looks healthy");

            touch(admin, EUCO_PROJECT, admin.share(EUCO_PROJECT, catalogue(), LOG));
            admin.checkout(EUCO_PROJECT, Branch.DEFAULT);
            assertTrue(node.cacheStats().entries() > 0,
                    "no tenant's work is cached on this node, so the assertion above is not about acme being "
                            + "excluded -- it would pass with the cache off, or with the policy refusing "
                            + "everything");
        }
    }

    // ---- fixture ---------------------------------------------------------------------------------------------

    /** Two tenants as above, with one of them kept out of the snapshot cache by configuration. */
    private static ServerLauncher.Config cacheExcluding(String tenant) {
        return ServerLauncher.Config.from(com.humanfactor.emf.repository.config.Config.of(
                ConfigSource.map(Map.of(
                        "vellum.repository.port", "0",
                        "vellum.admin.port", "0",
                        "vellum.users", "admin:admin",
                        VellumConfigKeys.OPERATORS, "admin",
                        VellumConfigKeys.DB_URL, "jdbc:h2:mem:nocache-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1",
                        VellumConfigKeys.TENANTS, "acme,euCo",
                        VellumConfigKeys.GOVERNANCE_PROJECT_TENANTS,
                        ACME_PROJECT + "=acme," + EUCO_PROJECT + "=euCo",
                        VellumConfigKeys.CACHE_DISABLED_TENANTS, tenant,
                        VellumConfigKeys.SNAPSHOT_INTERVAL, "1"))));
    }

    /** Two tenants, one project each, so an eviction can be attributed rather than merely counted. */
    private static ServerLauncher.Config twoTenantNode() {
        return ServerLauncher.Config.from(com.humanfactor.emf.repository.config.Config.of(
                ConfigSource.map(Map.of(
                        "vellum.repository.port", "0",
                        "vellum.admin.port", "0",
                        "vellum.users", "admin:admin",
                        VellumConfigKeys.OPERATORS, "admin",
                        VellumConfigKeys.DB_URL, "jdbc:h2:mem:shred2-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1",
                        VellumConfigKeys.ENCRYPTION_AT_REST, "true",
                        VellumConfigKeys.KEYRING_MASTER, "a-master-secret-for-this-test-only",
                        VellumConfigKeys.TENANTS, "acme,euCo",
                        VellumConfigKeys.GOVERNANCE_PROJECT_TENANTS,
                        ACME_PROJECT + "=acme," + EUCO_PROJECT + "=euCo",
                        VellumConfigKeys.SNAPSHOT_INTERVAL, "1"))));
    }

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
        touch(client, P, base);
    }

    /** A second version, so the project has history to cache and to lose. */
    private void touch(RepositoryHttpClient client, String projectId, VersionId base) {
        LogMessage log = new LogMessage("admin", Instant.ofEpochSecond(2), "touch");
        client.commit(projectId, Branch.DEFAULT, base,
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
