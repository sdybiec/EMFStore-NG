package com.humanfactor.emf.repository.it.tessera;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.PartitionCheckout;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.time.Instant;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Step 3 of {@code docs/design/partition-scoped-reads.md}: the wire verb and the client API.</b> One partition
 * over a real Jetty-free {@code RepositoryHttpServer}, asked for by a real {@code RepositoryHttpClient}.
 *
 * <h2>The two properties the note asks for by name</h2>
 *
 * <ul>
 *   <li><b>"the existing whole-project verbs unchanged"</b> — {@code checkout} on the same project, at the same
 *       version, still returns every element. Asserted on the <em>same fixture</em> as the scoped call, because
 *       a new route that quietly narrowed the old one would be the worst outcome available here and would not
 *       show up in any test of the new route alone.</li>
 *   <li><b>"small projects must not pay for this"</b> — a project that declared no cut answers the scoped call
 *       with {@code scoped: false} and serves {@code checkout} exactly as before. There is no new work on the
 *       path such a project takes.</li>
 * </ul>
 *
 * <h2>And the one this layer owes</h2>
 *
 * The fallback is <b>counted</b>. Step 2 declined to fall back on the grounds that a silent fallback makes the
 * feature unobservable, and deferred the counting to here; {@link RepositoryHttpClient#scopedCheckoutFallbacks()}
 * is where it landed, so a deployment can tell "partitioning is working" from "every call is returning empty",
 * which are otherwise the same observation.
 *
 * <p>The declaration is published through the provider rather than over the wire because it has no route — it is
 * ADR 0018's surface, set by the client that owns the metamodel. Step 3 is the read verb and not the publish one.
 */
class OnePartitionOverHttpTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1), "shared");
    private static final String P = "lib";
    private static final int RELEASES = 12;
    private static final int PER_RELEASE = 8;

    private RepositoryHttpServer server;
    private JdbcPersistenceProvider provider;

    @BeforeEach
    void start() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:http-partition-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        provider = new JdbcPersistenceProvider(ds);
        InMemoryAuthenticationStrategy users =
                new InMemoryAuthenticationStrategy().addUser("alice", "pw").addUser("bob", "pw");
        SessionManager sessions = new SessionManager(users);
        server = new RepositoryHttpServer(
                new SecuredRepositoryService(
                        // Interval 1, so every version carries a snapshot. NOT incidental: a scoped read is
                        // index-based and only a snapshot has an index, so at the default interval of 5 the
                        // branch head is a delta four times in five and this feature answers the negative. That
                        // is a real limitation of steps 2-3, recorded in the design note; here the fixture
                        // removes it so the tests are about the verb rather than about where the head landed.
                        new RepositoryService(new com.humanfactor.emf.repository.server.VersioningEngine(
                                provider, 1)),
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
    void one_partition_arrives_over_the_wire_with_its_root_and_the_size_it_skipped() {
        RepositoryHttpClient alice = login("alice");
        com.humanfactor.emf.repository.version.VersionId base = alice.share(P, catalogue(), LOG);
        declare(alice);
        // A commit after the declaration, so the head's snapshot carries a partitioning (v0 predates it).
        touch(alice, base);

        PartitionCheckout got = alice.checkoutPartition(P, "trunk", id("release-3")).orElseThrow(
                () -> new AssertionError("a declared project must serve a scoped checkout over HTTP"));

        assertEquals(id("release-3"), got.partition().root());
        assertEquals(PER_RELEASE + 1, got.partition().size(), "the release and its tracks");
        assertEquals(1 + RELEASES * (PER_RELEASE + 1), got.partition().snapshotElementCount(),
                "the response reports the whole snapshot's size, so the saving is in the answer");
        assertEquals("c=contains,releases;f=releases;w=2", got.partition().declarationFingerprint());
        assertEquals("trunk", got.branch());

        Set<ModelElementId> expected = new HashSet<>();
        expected.add(id("release-3"));
        for (int t = 0; t < PER_RELEASE; t++) {
            expected.add(id("r3-t" + t));
        }
        assertEquals(expected, idsOf(got.partition().members()));

        // Attributes survive the round trip -- the elements are elements, not husks with ids.
        assertEquals("track 2 of release 3",
                got.partition().members().elementForReading(id("r3-t2")).getAttribute("title"));

        assertEquals(0, alice.scopedCheckoutFallbacks(), "nothing fell back on this path");
    }

    /**
     * <b>The existing verb is untouched.</b> Same fixture, same head: a whole-project checkout still returns
     * every element. A scoped route that narrowed the unscoped one would pass every test of itself.
     */
    @Test
    void the_whole_project_verb_still_returns_the_whole_project() {
        RepositoryHttpClient alice = login("alice");
        com.humanfactor.emf.repository.version.VersionId base = alice.share(P, catalogue(), LOG);
        declare(alice);
        touch(alice, base);

        assertTrue(alice.checkoutPartition(P, "trunk", id("release-3")).isPresent(), "scoped works here");

        CheckoutResult whole = alice.checkout(P, "trunk");
        assertEquals(1 + RELEASES * (PER_RELEASE + 1), idsOf(whole.project()).size(),
                "the unscoped checkout must still carry every element of the project");
        assertTrue(idsOf(whole.project()).contains(id("r7-t4")), "including partitions nobody asked for");
    }

    /**
     * <b>Small projects do not pay.</b> No declaration, so no cut: the scoped call answers the negative and the
     * ordinary checkout behaves exactly as it always did.
     */
    @Test
    void a_project_that_declared_no_cut_answers_the_negative_and_is_otherwise_untouched() {
        RepositoryHttpClient alice = login("alice");
        alice.share(P, catalogue(), LOG);

        Optional<PartitionCheckout> scoped = alice.checkoutPartition(P, "trunk", id("release-3"));
        assertTrue(scoped.isEmpty(), "no declaration, so nothing to scope by");
        assertEquals(1, alice.scopedCheckoutFallbacks(),
                "and the client counted it -- the instrument that distinguishes a working deployment from one "
                        + "where every scoped call silently returns the whole project");

        assertEquals(1 + RELEASES * (PER_RELEASE + 1), idsOf(alice.checkout(P, "trunk").project()).size(),
                "the undeclared project's own checkout is unaffected by the route existing");
    }

    /** The negative is a 200 with a flag, not an error, so a wrong member is not a transport failure. */
    @Test
    void an_unknown_member_is_the_same_negative_rather_than_a_transport_error() {
        RepositoryHttpClient alice = login("alice");
        com.humanfactor.emf.repository.version.VersionId base = alice.share(P, catalogue(), LOG);
        declare(alice);
        touch(alice, base);

        assertTrue(alice.checkoutPartition(P, "trunk", id("release-999")).isEmpty());
        assertEquals(1, alice.scopedCheckoutFallbacks());
    }

    /**
     * <b>Gated on READ, the same permission as checking the project out</b> — a scoped read returns a subset of
     * what {@code checkout} returns, so anything weaker here would be a hole in that gate reachable by asking
     * for every partition in turn.
     */
    @Test
    void a_caller_without_read_is_refused_rather_than_given_a_fragment() {
        RepositoryHttpClient alice = login("alice");
        com.humanfactor.emf.repository.version.VersionId base = alice.share(P, catalogue(), LOG);
        declare(alice);
        touch(alice, base);

        RepositoryHttpClient bob = login("bob");
        assertThrows(RuntimeException.class, () -> bob.checkoutPartition(P, "trunk", id("release-3")),
                "bob has no grant on this project and must not receive part of it");
        assertThrows(RuntimeException.class, () -> bob.checkout(P, "trunk"),
                "and the same for the whole -- the two gates must agree, or the weaker one is the real one");
    }

    /** A fragment is not a checkout result, pinned at the API boundary this step introduced. */
    @Test
    void a_partition_checkout_is_not_a_checkout_result() {
        assertFalse(CheckoutResult.class.isAssignableFrom(PartitionCheckout.class),
                "PartitionCheckout must never become a CheckoutResult. A CheckoutResult is exactly what a "
                        + "client hands a commit as its base, and a fragment there states that every element "
                        + "outside the partition was deleted -- a clean commit and a destroyed project");
    }

    // ---- fixture ---------------------------------------------------------------------------------------------

    /**
     * Published through the <b>route</b>, as a client would.
     *
     * <p>This used to reach past the service into the provider, with the comment "the declaration has no wire
     * route, being ADR 0018's surface". That was true, and it was also why the whole feature was dormant: no
     * client could publish the fragmenting half, so on a running server {@code declarationFingerprint} was
     * always empty and every scoped read declined. The route exists now and the fixture uses it — a test that
     * reaches around the gap it is meant to cover is how that gap survived four steps.
     */
    private void declare(RepositoryHttpClient client) {
        client.setDeclaration(P, "releases,contains", "releases");
    }

    /** One commit after the declaration, so the branch head's snapshot carries a partitioning. */
    private void touch(RepositoryHttpClient client, com.humanfactor.emf.repository.version.VersionId base) {
        LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(2), "touch");
        client.commit(P, com.humanfactor.emf.repository.version.Branch.DEFAULT, base,
                new com.humanfactor.emf.repository.change.ChangePackage(java.util.List.of(
                        new com.humanfactor.emf.repository.operation.AttributeOperation(
                                id("r0-t0"), "title", "track 0 of release 0", "touched")), log),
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

    private static Set<ModelElementId> idsOf(Project project) {
        Set<ModelElementId> ids = new HashSet<>();
        for (ModelElementId id : project.elementIds()) {
            ids.add(id);
        }
        return ids;
    }

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    private RepositoryHttpClient login(String user) {
        RepositoryHttpClient client = new RepositoryHttpClient(
                java.net.URI.create("http://localhost:" + server.port()), HttpClient.newHttpClient());
        client.login(user, "pw");
        return client;
    }
}
