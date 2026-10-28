package com.humanfactor.emf.repository.it.tessera;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.partition.PartitionScopedReads;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>A standalone in-memory node declines a scoped read cleanly — 200 with the flag, not an error.</b>
 *
 * <h2>Why this test exists, and why it was named three times before being written</h2>
 *
 * The browser e2e tier found that the standalone default server cannot serve a partition-scoped read at all:
 * its banner says {@code standalone, in-memory}, and {@link PartitionScopedReads} is a probe precisely so that
 * a provider which cannot serve one declines instead of guessing — *"an in-memory provider holding decoded
 * versions can satisfy none of it"*. Three ledger entries then recorded the same missing assertion in the same
 * words: nothing checked that such a node answers {@code scoped: false} **cleanly** rather than failing some
 * other way. It was called cheap each time, which is exactly the kind of test that never gets written.
 *
 * <h2>What "cleanly" means here, precisely</h2>
 *
 * Every other precondition is deliberately satisfied: a declaration is published through the route and reads
 * back, a commit lands under it, the snapshot interval is 1 so the head carries a snapshot, and the member
 * asked for is a real element of a real partition. **The only thing missing is the provider's capability.** So
 * a failure of any other kind — a 500, a thrown exception, an empty project, a fragment missing members — is
 * attributable to this one cause rather than to a mis-built fixture.
 *
 * <p>And the negative arrives as a <b>200</b>: {@link RepositoryHttpClient} throws on a non-2xx status, so an
 * empty {@code Optional} from {@code checkoutPartition} is itself the proof that the server answered normally.
 * That is the shape {@code encodePartitionCheckout} documents — "a normal answer, not an error" — checked on
 * the one deployment where the answer is *always* negative.
 *
 * <h2>What this class is NOT about</h2>
 *
 * It is about the bare store, assembled by hand. It is <em>not</em> about the standalone deployment, which
 * wraps that store in the caching decorator because {@code vellum.cache.enabled} defaults to {@code true} —
 * a decorator that answers the engine's probe differently. That is
 * {@link TheStandaloneNodeTheLauncherActuallyBuildsTest}, written once reading the launcher showed the gap
 * three ledger entries had named was not the gap they described.
 */
class AnInMemoryNodeDeclinesScopedReadsCleanlyTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1), "shared");
    private static final String P = "lib";
    private static final int RELEASES = 4;
    private static final int PER_RELEASE = 3;

    private RepositoryHttpServer server;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        server = new RepositoryHttpServer(
                new SecuredRepositoryService(
                        // The bare in-memory provider. NOT the shape `ServerLauncher` builds: this comment used
                        // to claim it was, and `TheStandaloneNodeTheLauncherActuallyBuildsTest` was written
                        // after reading the launcher and finding it wraps the store in the caching decorator
                        // unconditionally, with `vellum.cache.enabled` defaulting to true. This class is the
                        // store's own behaviour; that one is the deployment's. Interval 1 so the head carries a
                        // snapshot — removing the one other reason a scoped read declines, so that what is left
                        // is the capability.
                        new RepositoryService(new VersioningEngine(new InMemoryPersistenceProvider(), 1)),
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
     * The whole point: everything is right except the store, and the answer is the ordinary negative.
     */
    @Test
    void the_negative_is_a_normal_answer_with_everything_else_satisfied() {
        RepositoryHttpClient alice = login();
        VersionId base = alice.share(P, catalogue(), LOG);

        // Every precondition but the capability.
        alice.setDeclaration(P, "releases,contains", "releases");
        assertTrue(alice.declaration(P).isPresent(), "the declaration published and reads back on this node too");
        touch(alice, base);

        // An empty Optional rather than a thrown exception IS the 200: this client throws on non-2xx.
        assertTrue(alice.checkoutPartition(P, Branch.DEFAULT, id("r1-t1")).isEmpty(),
                "an in-memory node cannot serve a scoped read, and must say so as a 200 with scoped:false "
                        + "rather than as a transport error -- the route documents the negative as a normal "
                        + "answer, and this is the deployment where it is the ONLY answer");

        assertEquals(1, alice.scopedCheckoutFallbacks(),
                "and the fallback is counted, which is what makes a deployment where partitioning does nothing "
                        + "distinguishable from one where it works");
    }

    /**
     * The project is intact, which is what makes the negative a capability answer rather than a broken fixture.
     * If the whole-project read were also failing, the test above would prove nothing about partitioning.
     */
    @Test
    void the_same_node_serves_the_whole_project_perfectly_well() {
        RepositoryHttpClient alice = login();
        VersionId base = alice.share(P, catalogue(), LOG);
        alice.setDeclaration(P, "releases,contains", "releases");
        touch(alice, base);

        CheckoutResult whole = alice.checkout(P, Branch.DEFAULT);

        assertEquals(RELEASES * (PER_RELEASE + 1) + 1, count(whole.project().elementIds()),
                "the unscoped verb returns every element, so the node is healthy and the scoped negative is "
                        + "about the capability and nothing else");
        assertEquals(0, alice.scopedCheckoutFallbacks(), "and a whole-project read is not a fallback");
    }

    /**
     * Why it declines, pinned structurally so the behaviour above cannot be fixed by accident in the wrong
     * place. {@code VersioningEngine.readPartition} is a single {@code instanceof} over this probe; a store that
     * gained the interface without being able to honour it would start answering, and a fragment short of
     * members is indistinguishable from a small partition.
     */
    @Test
    void the_in_memory_provider_does_not_claim_the_capability() {
        // Through the interface the engine's probe actually sees. Writing this against the concrete type does
        // not compile at all -- the class is `final` and does not implement the probe, so javac rejects the
        // `instanceof` as provably false. That is a stronger guarantee than this assertion, and it is also
        // invisible in a test report, so the assertion stays: it is what fails loudly on the day the class
        // gains the interface without being able to honour it.
        PersistenceProvider provider = new InMemoryPersistenceProvider();
        assertFalse(provider instanceof PartitionScopedReads,
                "InMemoryPersistenceProvider must not implement PartitionScopedReads. It holds decoded "
                        + "versions, so it has no FORMAT_5 blob to read a stored partitioning out of -- the "
                        + "probe exists so that this provider declines rather than guesses");
    }

    /** And the engine declines rather than throwing, which is the layer the route's 200 is built on. */
    @Test
    void the_engine_declines_rather_than_throwing_over_an_in_memory_store() {
        InMemoryPersistenceProvider provider = new InMemoryPersistenceProvider();
        VersioningEngine engine = new VersioningEngine(provider, 1);
        VersionId root = engine.share(P, catalogue(), LOG).id();
        provider.setDeclaration(P, "releases,contains", "releases");

        assertTrue(engine.readPartition(P, root, id("r1-t1")).isEmpty(),
                "the engine's probe returns empty for a provider without the capability; throwing here is what "
                        + "would surface as the 500 this whole class exists to rule out");
    }

    // ---- fixture ---------------------------------------------------------------------------------------------

    private void touch(RepositoryHttpClient client, VersionId base) {
        LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(2), "touch");
        client.commit(P, Branch.DEFAULT, base,
                new ChangePackage(List.of(
                        new AttributeOperation(id("r0-t0"), "title", null, "touched")), log),
                log);
    }

    private RepositoryHttpClient login() {
        RepositoryHttpClient client = new RepositoryHttpClient(
                java.net.URI.create("http://localhost:" + server.port()), HttpClient.newHttpClient());
        client.login("alice", "pw");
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
