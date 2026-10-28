package com.humanfactor.emf.repository.it.tessera;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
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
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>The write that made the read reachable.</b>
 *
 * <h2>The gap this closes, and why nothing caught it</h2>
 *
 * All four steps of {@code docs/design/partition-scoped-reads.md} were built, tested, and <b>dormant on every
 * running server</b>. {@code declarationFingerprint} requires both halves of a declaration; nothing outside a
 * test ever published the fragmenting half, because no service method and no route could. So on a real server
 * it was always empty, both stores declined every scoped read before loading anything, and
 * {@code assignmentFor} stamped every snapshot "no declaration". The feature worked and could not be reached.
 *
 * <p>Every test of it reached past the service into the provider to call {@code setFragmenting} directly —
 * which is precisely why they passed while the server could not do it. Nine ledger entries recorded a
 * concurrency gap in this code without noticing that production could not enter it at all.
 *
 * <p>So this test is deliberately written the other way round: <b>everything here goes through the client</b>,
 * and the first assertion is the dormancy itself, so that the day the publish path regresses this fails rather
 * than silently returning to answering {@code scoped: false} forever.
 */
class APublishedDeclarationMakesScopedReadsReachableTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1), "shared");
    private static final String P = "lib";
    private static final int RELEASES = 6;
    private static final int PER_RELEASE = 4;

    private RepositoryHttpServer server;

    @BeforeEach
    void start() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:declaration-route-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        InMemoryAuthenticationStrategy users =
                new InMemoryAuthenticationStrategy().addUser("alice", "pw").addUser("bob", "pw");
        SessionManager sessions = new SessionManager(users);
        server = new RepositoryHttpServer(
                new SecuredRepositoryService(
                        // Interval 1 so every version carries a snapshot, as the step-3 test explains: a scoped
                        // read is index-based, and at the default interval the head is a delta four times in
                        // five. This fixture is about the publish, not about where the head landed.
                        new RepositoryService(new VersioningEngine(new JdbcPersistenceProvider(ds), 1)),
                        sessions, new AclAuthorizationStrategy()),
                sessions, 0).start();
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    /**
     * The whole point, in one run: dormant before the publish, reachable after it, through the routes a client
     * actually has.
     */
    @Test
    void a_project_shared_through_the_ordinary_route_is_unscoped_until_a_declaration_is_published() {
        RepositoryHttpClient alice = login("alice");
        VersionId base = alice.share(P, catalogue(), LOG);

        // ---- before: the dormancy, asserted rather than assumed
        assertTrue(alice.declaration(P).isEmpty(),
                "a project shared through /share has published no declaration -- /share carries containment "
                        + "only, and containment alone cannot name a cut");
        VersionId beforeDeclaring = touch(alice, base, "before");
        assertTrue(alice.checkoutPartition(P, Branch.DEFAULT, id("release-3")).isEmpty(),
                "with no declaration there is nothing to scope, which is what every running server did for the "
                        + "whole of steps 1-4");

        // ---- the publish
        RepositoryHttpClient.Declaration published =
                alice.setDeclaration(P, "releases,contains", "releases").orElseThrow();
        assertEquals("releases,contains", published.containmentFeatures());
        assertEquals("releases", published.fragmentingFeatures());
        assertEquals(published, alice.declaration(P).orElseThrow(), "and it reads back");

        // ---- after: one commit under the declaration, and the head can be read by partition
        touch(alice, beforeDeclaring, "after");
        var scoped = alice.checkoutPartition(P, Branch.DEFAULT, id("release-3")).orElseThrow();
        assertEquals(id("release-3"), scoped.partition().root());
        assertEquals(PER_RELEASE + 1, scoped.partition().size(), "the release and its tracks, and nothing else");
        assertEquals(RELEASES * (PER_RELEASE + 1) + 1, scoped.partition().snapshotElementCount(),
                "and the response reports the whole snapshot's size, so the saving is stated not inferred");
    }

    /**
     * <b>Publishing does not re-partition history</b>, which is the property a caller is most likely to assume
     * wrongly. An assignment is computed where a snapshot is stored, so the version committed before the
     * declaration carries none and a scoped read of it still declines — while the head, committed after, scopes.
     */
    @Test
    void a_declaration_governs_later_commits_and_does_not_reach_back() {
        RepositoryHttpClient alice = login("alice");
        VersionId base = alice.share(P, catalogue(), LOG);
        VersionId undeclared = touch(alice, base, "before");

        alice.setDeclaration(P, "releases,contains", "releases");
        touch(alice, undeclared, "after");

        assertTrue(alice.checkoutPartitionAt(P, undeclared, id("release-3")).isEmpty(),
                "the earlier snapshot was stamped before the declaration existed, and serving today's cut for "
                        + "it would hand back a subset computed under a declaration it was never written under");
        assertTrue(alice.checkoutPartition(P, Branch.DEFAULT, id("release-3")).isPresent(),
                "while the head, committed after the publish, scopes");
    }

    /** Retracting either half retracts the declaration, and later commits stop carrying a partitioning. */
    @Test
    void retracting_a_half_returns_the_project_to_unscoped() {
        RepositoryHttpClient alice = login("alice");
        VersionId base = alice.share(P, catalogue(), LOG);
        alice.setDeclaration(P, "releases,contains", "releases");
        VersionId declared = touch(alice, base, "declared");
        assertTrue(alice.checkoutPartition(P, Branch.DEFAULT, id("release-3")).isPresent());

        assertTrue(alice.setDeclaration(P, "releases,contains", null).isEmpty(),
                "one half is not a declaration, so the response is the negative");
        assertTrue(alice.declaration(P).isEmpty());

        touch(alice, declared, "retracted");
        assertTrue(alice.checkoutPartition(P, Branch.DEFAULT, id("release-3")).isEmpty(),
                "a commit after the retraction carries no partitioning again");
    }

    /**
     * ADMINISTER, not WRITE — the gate {@code uploadMetamodel} uses, for the same reason: this decides how every
     * later snapshot is cut. A reader must not be able to change it, and the check is that bob cannot.
     */
    @Test
    void a_caller_without_administer_cannot_publish_a_declaration() {
        RepositoryHttpClient alice = login("alice");
        alice.share(P, catalogue(), LOG);

        RepositoryHttpClient bob = login("bob");
        assertThrows(RuntimeException.class, () -> bob.setDeclaration(P, "releases,contains", "releases"),
                "bob holds no grant on this project and must not be able to re-cut it");
        assertTrue(alice.declaration(P).isEmpty(), "and the refused call published nothing");
    }

    // ---- fixture ---------------------------------------------------------------------------------------------

    private VersionId touch(RepositoryHttpClient client, VersionId base, String value) {
        LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(2), "touch");
        return client.commit(P, Branch.DEFAULT, base,
                new ChangePackage(List.of(
                        new AttributeOperation(id("r0-t0"), "title", null, value)), log),
                log);
    }

    private RepositoryHttpClient login(String user) {
        RepositoryHttpClient client = new RepositoryHttpClient(
                java.net.URI.create("http://localhost:" + server.port()), HttpClient.newHttpClient());
        client.login(user, "pw");
        return client;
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
