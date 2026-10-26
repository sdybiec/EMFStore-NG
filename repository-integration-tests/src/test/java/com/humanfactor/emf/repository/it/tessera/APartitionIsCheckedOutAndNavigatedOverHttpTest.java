package com.humanfactor.emf.repository.it.tessera;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.emf.PartitionedCheckout;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceFactoryImpl;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>All four steps of {@code docs/design/partition-scoped-reads.md} on one path, through a real server.</b>
 *
 * <h2>Why this test is the point</h2>
 *
 * The four steps were built and verified separately — an index-based server read, a wire verb, a client call, a
 * proxy layer — each with green tests, all of them inside the 51-check gate, and <b>no caller joining them
 * up</b>. The ledger recorded that as the gap: *"a green gate over four separated surfaces is not evidence that
 * the path through them works."* This is that evidence, and nothing smaller is.
 *
 * <p>One client, one Jetty-free {@code RepositoryHttpServer}, a declared project of 12 partitions. The client
 * asks for <b>one</b> of them, gets an EMF model, and follows a reference out of it — which has to reach the
 * server a second time, because the neighbour was never sent.
 */
class APartitionIsCheckedOutAndNavigatedOverHttpTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1), "shared");
    private static final String P = "lib";
    private static final int RELEASES = 12;
    private static final int PER_RELEASE = 6;

    private RepositoryHttpServer server;
    private JdbcPersistenceProvider provider;

    @BeforeEach
    void start() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:e2e-partition-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        provider = new JdbcPersistenceProvider(ds);
        SessionManager sessions = new SessionManager(
                new InMemoryAuthenticationStrategy().addUser("alice", "pw"));
        server = new RepositoryHttpServer(
                // Interval 1 so the head carries a snapshot. The default of 5 would answer the negative four
                // times in five -- step 3's recorded limitation, not an artefact of this fixture.
                new SecuredRepositoryService(new RepositoryService(new VersioningEngine(provider, 1)),
                        sessions, new AclAuthorizationStrategy()),
                sessions, 0).start();
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void one_partition_is_checked_out_and_its_outbound_reference_followed_over_http() {
        RepositoryHttpClient alice = login();
        VersionId base = alice.share(P, catalogue(), LOG);
        provider.setContainment(P, "releases,contains");
        provider.setFragmenting(P, "releases");
        touch(alice, base);

        EPackage metamodel = metamodel();
        ResourceSet set = resourceSet();

        // ---- steps 2 and 3: one partition over the wire -----------------------------------------------------
        PartitionedCheckout.Opened opened = PartitionedCheckout
                .open(alice, P, "trunk", id("release-3"), metamodel, set)
                .orElseThrow(() -> new AssertionError("the four steps must join up: a declared project with a "
                        + "snapshot-bearing head has to serve a scoped checkout"));

        assertEquals(id("release-3"), opened.checkout().partition().root());
        assertEquals(PER_RELEASE + 1, opened.checkout().partition().size(), "the release and its tracks");
        assertEquals(1 + RELEASES * (PER_RELEASE + 1), opened.checkout().partition().snapshotElementCount());
        assertTrue(opened.checkout().partition().fractionNotRead() > 0.9,
                "a 7-element read of a 91-element project: " + opened.checkout().partition().fractionNotRead());

        // ---- step 4: the edge out of the partition is there, and following it fetches the neighbour ----------
        assertEquals(1, opened.proxied(), "release-3 points at release-4, which was not sent");
        assertTrue(opened.complete(), "and that edge is represented rather than lost");
        assertEquals(0, opened.resolver().fetches(), "nothing has been followed yet");

        EObject release = opened.resource().getEObject("release-3");
        assertNotNull(release, "the fragment's own root resolves by id");
        assertEquals("release three", release.eGet(attribute(release, "title")));

        // A plain eGet. The caller does not know partitioning exists; EMF resolves the proxy on access and the
        // resolver turns that into a second HTTP call.
        EObject neighbour = (EObject) release.eGet(reference(release, "sequel"));

        assertFalse(neighbour.eIsProxy(), "the proxy resolved");
        assertEquals("release four", neighbour.eGet(attribute(neighbour, "title")),
                "and the neighbour's attributes came from the server, which never sent it the first time");
        assertEquals(1, opened.resolver().fetches(), "exactly one extra fetch, caused by the read");

        // ---- and the whole thing cost two scoped calls, not a whole-project checkout ------------------------
        assertEquals(0, alice.scopedCheckoutFallbacks(),
                "neither call fell back; a deployment reading this equal to its call count is one where "
                        + "partitioning is doing nothing");
    }

    /**
     * <b>The version is pinned across the hop.</b> The fragment is read at v1; the branch then advances. A
     * proxy followed afterwards must still resolve against v1 — otherwise the model would hold a fragment from
     * one version and a neighbour from another, a torn read nothing downstream could detect.
     */
    @Test
    void a_proxy_followed_after_the_branch_moved_still_resolves_at_the_version_it_was_read_at() {
        RepositoryHttpClient alice = login();
        VersionId base = alice.share(P, catalogue(), LOG);
        provider.setContainment(P, "releases,contains");
        provider.setFragmenting(P, "releases");
        VersionId v1 = touch(alice, base);

        PartitionedCheckout.Opened opened = PartitionedCheckout
                .open(alice, P, "trunk", id("release-3"), metamodel(), resourceSet()).orElseThrow();
        assertEquals(v1, opened.version(), "read at the head as it was");

        // The branch moves: release-4's title changes after the fragment was taken.
        alice.commit(P, com.humanfactor.emf.repository.version.Branch.DEFAULT, v1,
                new ChangePackage(List.of(new AttributeOperation(
                        id("release-4"), "title", "release four", "RENAMED")), LOG), LOG);

        EObject release = opened.resource().getEObject("release-3");
        EObject neighbour = (EObject) release.eGet(reference(release, "sequel"));

        assertEquals("release four", neighbour.eGet(attribute(neighbour, "title")),
                "the neighbour must come from v1, where this fragment was read. Resolving against the branch "
                        + "head would return RENAMED and put two versions in one model -- the torn read the "
                        + "pinned version in the proxy URI exists to prevent, and the reason the fetch behind "
                        + "it is version-addressed rather than branch-addressed");
    }

    /** An undeclared project declines, and the caller's remedy is the ordinary checkout. */
    @Test
    void a_project_that_cannot_be_scoped_declines_and_the_whole_project_checkout_still_works() {
        RepositoryHttpClient alice = login();
        alice.share(P, catalogue(), LOG);

        assertTrue(PartitionedCheckout.open(alice, P, "trunk", id("release-3"), metamodel(), resourceSet())
                .isEmpty(), "no declaration, so no scoped checkout");
        assertEquals(1, alice.scopedCheckoutFallbacks(), "and the client counted it");

        assertEquals(1 + RELEASES * (PER_RELEASE + 1),
                countOf(alice.checkout(P, "trunk").project()),
                "the remedy is the unscoped verb, which is untouched");
    }

    // ---- fixture ---------------------------------------------------------------------------------------------

    private VersionId touch(RepositoryHttpClient client, VersionId base) {
        LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(2), "touch");
        return client.commit(P, com.humanfactor.emf.repository.version.Branch.DEFAULT, base,
                new ChangePackage(List.of(new AttributeOperation(
                        id("r0-t0"), "title", "track 0 of release 0", "touched")), log), log);
    }

    /** 12 releases of 6 tracks; release-N points at release-N+1, so every partition has one outbound edge. */
    private static Project catalogue() {
        InMemoryProject project = new InMemoryProject();
        ModelElement catalogue = ModelElement.create(id("catalogue"), "Catalogue");
        project.addElement(catalogue);
        for (int r = 0; r < RELEASES; r++) {
            ModelElement release = ModelElement.create(id("release-" + r), "Release");
            release.setAttribute("title", "release " + word(r));
            project.addElement(release);
            catalogue.references("releases").add(id("release-" + r));
            for (int t = 0; t < PER_RELEASE; t++) {
                ModelElement track = ModelElement.create(id("r" + r + "-t" + t), "Track");
                track.setAttribute("title", "track " + t + " of release " + r);
                project.addElement(track);
                release.references("contains").add(id("r" + r + "-t" + t));
            }
        }
        for (int r = 0; r + 1 < RELEASES; r++) {
            project.elementForReading(id("release-" + r)).references("sequel").add(id("release-" + (r + 1)));
        }
        return project;
    }

    private static String word(int n) {
        List<String> words = List.of("zero", "one", "two", "three", "four", "five", "six", "seven", "eight",
                "nine", "ten", "eleven");
        return words.get(n);
    }

    private static EPackage metamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage pkg = f.createEPackage();
        pkg.setName("music");
        pkg.setNsPrefix("music");
        pkg.setNsURI("http://example.com/music-e2e");

        EClass track = f.createEClass();
        track.setName("Track");
        EAttribute trackTitle = f.createEAttribute();
        trackTitle.setName("title");
        trackTitle.setEType(EcorePackage.Literals.ESTRING);
        track.getEStructuralFeatures().add(trackTitle);

        EClass release = f.createEClass();
        release.setName("Release");
        EAttribute title = f.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        release.getEStructuralFeatures().add(title);
        EReference contains = f.createEReference();
        contains.setName("contains");
        contains.setEType(track);
        contains.setUpperBound(-1);
        contains.setContainment(true);
        release.getEStructuralFeatures().add(contains);
        EReference sequel = f.createEReference();
        sequel.setName("sequel");
        sequel.setEType(release);
        release.getEStructuralFeatures().add(sequel);

        EClass catalogue = f.createEClass();
        catalogue.setName("Catalogue");
        EReference releases = f.createEReference();
        releases.setName("releases");
        releases.setEType(release);
        releases.setUpperBound(-1);
        releases.setContainment(true);
        catalogue.getEStructuralFeatures().add(releases);

        pkg.getEClassifiers().add(track);
        pkg.getEClassifiers().add(release);
        pkg.getEClassifiers().add(catalogue);
        return pkg;
    }

    private static ResourceSet resourceSet() {
        ResourceSet set = new ResourceSetImpl();
        set.getResourceFactoryRegistry().getExtensionToFactoryMap().put("*", new XMIResourceFactoryImpl());
        return set;
    }

    private static int countOf(Project project) {
        int n = 0;
        for (ModelElementId ignored : project.elementIds()) {
            n++;
        }
        return n;
    }

    private static EReference reference(EObject eo, String name) {
        return (EReference) eo.eClass().getEStructuralFeature(name);
    }

    private static EAttribute attribute(EObject eo, String name) {
        return (EAttribute) eo.eClass().getEStructuralFeature(name);
    }

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    private RepositoryHttpClient login() {
        RepositoryHttpClient client = new RepositoryHttpClient(
                java.net.URI.create("http://localhost:" + server.port()), HttpClient.newHttpClient());
        client.login("alice", "pw");
        return client;
    }
}
