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
import com.humanfactor.emf.repository.partition.PartitionScopedReads;
import com.humanfactor.emf.repository.server.persistence.CachingProviderFactory;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>The standalone node {@code ServerLauncher} actually builds is not a bare in-memory provider, and this is
 * the test three ledger entries asked for.</b>
 *
 * <h2>The gap, and why naming it three times was not enough</h2>
 *
 * {@link AnInMemoryNodeDeclinesScopedReadsCleanlyTest} hand-builds an {@link InMemoryPersistenceProvider} and
 * each of the three entries that named the remaining gap described it the same way — *"the test builds the
 * provider directly and does not assert {@code ServerLauncher} chooses it"*. That phrasing contains an
 * assumption, and the assumption is **false**: the launcher does not hand the engine a bare in-memory store at
 * all. It builds one and then wraps it, unconditionally, in
 * {@link CachingProviderFactory#assemble(CachingProviderFactory.Settings, PersistenceProvider, java.util.function.Function)}
 * — and {@code vellum.cache.enabled} defaults to {@code true}. So the shipped standalone deployment runs a
 * {@code CachingPersistenceProvider} over an in-memory delegate, which is a **different class with a different
 * answer to the engine's probe**: the decorator implements {@link PartitionScopedReads} unconditionally, where
 * the bare store does not implement it at all.
 *
 * <h2>Why the behaviour is nonetheless right, by a mechanism two entries got wrong</h2>
 *
 * Those entries also recorded that the decorator *"delegates {@code readPartition}, so it scopes when its
 * delegate does"*. It does not delegate it — it implements the algorithm itself, from
 * {@code declarationFingerprint} (delegated) and {@code lazySnapshotAt}. The decline happens one layer deeper
 * than advertised: {@code lazySnapshotAt} probes the delegate for {@code LazySnapshotReads}, the in-memory
 * provider does not implement that either, and the empty snapshot collapses the scoped read to empty.
 *
 * <p>The outcome a client sees is therefore the same ordinary negative the sibling test pins, which is why the
 * browser e2e tier was green throughout and why nothing forced the mechanism to be checked. **A correct
 * conclusion reached through a wrong mechanism is the thing a test pins and a ledger entry cannot**: the
 * decorator claims a capability it cannot honour, and stays correct only because a second, unrelated probe
 * happens to fail first.
 */
class TheStandaloneNodeTheLauncherActuallyBuildsTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.ofEpochSecond(1), "shared");
    private static final String P = "lib";
    private static final int RELEASES = 3;
    private static final int PER_RELEASE = 3;

    /**
     * The deployment, end to end: a node booted by the launcher with no {@code vellum.db.url}, driven over HTTP,
     * declines a scoped read as a 200 — with every other precondition satisfied, exactly as the sibling test
     * arranges them, but against the provider chain the launcher really assembles.
     */
    @Test
    void theLauncherSStandaloneNodeDeclinesAScopedReadAsANormalAnswer() {
        try (ServerLauncher.Node node = ServerLauncher.launch(standalone())) {
            RepositoryHttpClient admin = login(node);
            VersionId base = admin.share(P, catalogue(), LOG);

            admin.setDeclaration(P, "releases,contains", "releases");
            assertTrue(admin.declaration(P).isPresent(),
                    "the declaration route works on a launcher-built standalone node");
            touch(admin, base);

            // An empty Optional rather than a throw IS the 200: RepositoryHttpClient throws on non-2xx.
            assertTrue(admin.checkoutPartition(P, Branch.DEFAULT, id("r1-t1")).isEmpty(),
                    "the shipped standalone node cannot serve a scoped read and must say so as a normal "
                            + "answer; this is the deployment where the negative is the only answer");
            assertEquals(1, admin.scopedCheckoutFallbacks(),
                    "and the fallback is counted on the node the launcher built, not only on a hand-wired one");
        }
    }

    /**
     * The same node serves the whole project, so the negative above is about the capability rather than a node
     * that cannot serve anything. The sibling test makes this point against a hand-built provider; it has to be
     * remade here because a different provider chain is under test.
     */
    @Test
    void theSameLauncherBuiltNodeServesTheWholeProject() {
        try (ServerLauncher.Node node = ServerLauncher.launch(standalone())) {
            RepositoryHttpClient admin = login(node);
            VersionId base = admin.share(P, catalogue(), LOG);
            admin.setDeclaration(P, "releases,contains", "releases");
            touch(admin, base);

            assertEquals(RELEASES * (PER_RELEASE + 1) + 1,
                    count(admin.checkout(P, Branch.DEFAULT).project().elementIds()),
                    "the unscoped verb returns every element, so the node is healthy");
            assertEquals(0, admin.scopedCheckoutFallbacks(), "and a whole-project read is not a fallback");
        }
    }

    /**
     * <b>The composition claim, pinned at the seam built for it.</b> {@code cacheStats()} is non-null exactly
     * when the caching decorator is in the read path — its own javadoc records that the cache's first tests
     * stayed green with the assembly bypassed entirely, because a cache is transparent and behaviour alone
     * cannot distinguish one that is installed from one that is not.
     *
     * <p>So this is the assertion that makes the two tests above tests of the *deployment*: a standalone node,
     * given no cache configuration at all, is running the decorator. Without it they would merely be two more
     * tests of whatever the launcher happens to build.
     */
    @Test
    void aStandaloneNodeRunsTheCachingDecoratorByDefault() {
        try (ServerLauncher.Node node = ServerLauncher.launch(standalone())) {
            assertNotNull(node.cacheStats(),
                    "a standalone node with no vellum.cache.* configuration must still be running the caching "
                            + "decorator -- the default is on, which is what makes 'the launcher uses the "
                            + "in-memory provider' an incomplete description of this deployment");
        }
        assertTrue(CachingProviderFactory.Settings.defaults().enabled(),
                "and the default is on in the factory too, not only in the config schema; these are two "
                        + "statements of one fact and the launcher reads the second");
    }

    /**
     * <b>The decorator over an in-memory delegate, which three entries recorded as untested in either
     * direction.</b> Both directions, and they disagree — which is the finding:
     *
     * <ul>
     *   <li>it <b>claims</b> {@link PartitionScopedReads}, unlike its delegate, so the engine's probe says yes;</li>
     *   <li>it nonetheless <b>declines</b>, because {@code lazySnapshotAt} probes the delegate for
     *       {@code LazySnapshotReads} and an in-memory store does not implement that either.</li>
     * </ul>
     *
     * Pinning both halves is the point. Pinning only the second would let someone "fix" the first by making the
     * decorator's interface conditional and keep this green; pinning only the first would read as an endorsement
     * of a capability claim that nothing honours.
     */
    @Test
    void theCachingDecoratorOverAnInMemoryStoreClaimsTheCapabilityAndStillDeclines() {
        // Through the PersistenceProvider type, not the concrete class: writing `new InMemoryPersistenceProvider()
        // instanceof PartitionScopedReads` is a COMPILE error, because the class is final and does not
        // implement the probe. The sibling test's comment records that; this test hit it again by writing the
        // concrete type anyway, which is the second time the language has caught this and is a fair argument
        // that the assertion below is worth keeping rather than deleting as redundant.
        PersistenceProvider delegate = new InMemoryPersistenceProvider();
        PersistenceProvider decorated = CachingProviderFactory
                .assemble(CachingProviderFactory.Settings.defaults(), delegate, p -> "t")
                .provider();

        assertTrue(decorated instanceof PartitionScopedReads,
                "the caching decorator implements the probe unconditionally, so the engine WILL route a scoped "
                        + "read into it even over a delegate that cannot serve one");
        assertFalse(delegate instanceof PartitionScopedReads,
                "while its delegate does not -- the pair is the whole point: wrapping a store that declines in a "
                        + "decorator that claims changes the engine's answer to the probe");

        // The declaration must be published BEFORE asking, or this assertion passes through the wrong door.
        // `readPartition` returns empty immediately when `declarationFingerprint` is absent, so without this
        // line the test would be green via "no declaration" while claiming to demonstrate the lazy-snapshot
        // probe. A falsification caught exactly that: injecting a throw at the end of `readPartition` left this
        // test green, because control never reached the injected line.
        decorated.setDeclaration(P, "releases,contains", "releases");
        assertTrue(decorated.declarationFingerprint(P).isPresent(),
                "the fingerprint is present, so the empty answer below cannot be the no-declaration case");

        assertTrue(((PartitionScopedReads) decorated)
                        .readPartition(P, VersionId.of("v1"), id("r1-t1")).isEmpty(),
                "and the answer is still empty, by way of lazySnapshotAt finding a delegate that is not "
                        + "LazySnapshotReads -- NOT by delegating readPartition, which this class does not do");
    }

    /**
     * <b>The flag that selects between the two provider shapes, which nothing asserted.</b> The previous entry
     * recorded the pair as covered in both directions — the bare store by the sibling class, the decorator by
     * the tests above — and then named the remaining hole precisely: no test said that
     * {@code vellum.cache.enabled} is what chooses between them.
     *
     * <p>So: the same node, the same everything else, the flag off. {@code cacheStats()} must go null, which is
     * the decorator leaving the read path — and the scoped read must still decline, because with the cache gone
     * the provider is the bare in-memory store the sibling class pins, which cannot scope either. The two
     * assertions are a pair on purpose: the first alone would pass if the flag disabled something unrelated,
     * and the second alone passes on both shapes.
     */
    @Test
    void theCacheEnabledFlagIsWhatSelectsBetweenTheTwoProviderShapes() {
        try (ServerLauncher.Node on = ServerLauncher.launch(standalone())) {
            assertNotNull(on.cacheStats(), "the control: default on, decorator in the path");
        }
        try (ServerLauncher.Node off = ServerLauncher.launch(standaloneWithoutCache())) {
            assertNull(off.cacheStats(),
                    "vellum.cache.enabled=false must take the decorator out of the read path, leaving the bare "
                            + "in-memory provider -- the shape AnInMemoryNodeDeclinesScopedReadsCleanlyTest "
                            + "builds by hand");

            RepositoryHttpClient admin = login(off);
            VersionId base = admin.share(P, catalogue(), LOG);
            admin.setDeclaration(P, "releases,contains", "releases");
            touch(admin, base);

            assertTrue(admin.checkoutPartition(P, Branch.DEFAULT, id("r1-t1")).isEmpty(),
                    "and it still declines, because neither shape can scope over an in-memory store -- the "
                            + "flag changes which class answers the probe, not the answer a client sees");
        }
    }

    // ---- fixture ---------------------------------------------------------------------------------------------

    /** A standalone node: no {@code vellum.db.url}, ephemeral ports, interval 1 so the head carries a snapshot. */
    private static ServerLauncher.Config standalone() {
        return ServerLauncher.Config.from(com.humanfactor.emf.repository.config.Config.of(
                ConfigSource.map(Map.of(
                        "vellum.repository.port", "0",
                        "vellum.admin.port", "0",
                        "vellum.users", "admin:admin",
                        VellumConfigKeys.SNAPSHOT_INTERVAL, "1"))));
    }

    /** The same node with the snapshot cache off, which is the only difference under test. */
    private static ServerLauncher.Config standaloneWithoutCache() {
        return ServerLauncher.Config.from(com.humanfactor.emf.repository.config.Config.of(
                ConfigSource.map(Map.of(
                        "vellum.repository.port", "0",
                        "vellum.admin.port", "0",
                        "vellum.users", "admin:admin",
                        VellumConfigKeys.CACHE_ENABLED, "false",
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

    private static int count(Iterable<ModelElementId> ids) {
        int n = 0;
        for (ModelElementId ignored : ids) {
            n++;
        }
        return n;
    }

    private static ModelElementId id(String value) {
        return ModelElementId.fromString(value);
    }
}
