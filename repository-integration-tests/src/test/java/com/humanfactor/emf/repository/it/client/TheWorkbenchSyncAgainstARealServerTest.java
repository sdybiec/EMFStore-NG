package com.humanfactor.emf.repository.it.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.PushConflictException;
import com.humanfactor.emf.repository.client.workspace.SyncRetry;
import com.humanfactor.emf.repository.clientkit.sync.CommitViewModel;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * What the workbench's Sync action actually does against a real server, now that it goes through
 * {@code CommitViewModel#push} instead of the locked {@code sync}.
 *
 * <h2>Why this exists, and what it corrected</h2>
 * The commit that moved Sync onto the optimistic loop was verified by six unit tests over a scripted gateway,
 * the bytecode inventory guard, and the SWTBot suite — none of which runs a server. Written to close that gap,
 * this test <b>contradicted the commit message that preceded it</b>, which is the best possible reason for it to
 * exist.
 *
 * <p>{@code RebasingPush} does rebase for as many rounds as the head keeps moving. But a round requires
 * {@code update()} to come back anything other than {@code CONFLICT}, and through a default
 * {@code ControllerSyncGateway} it cannot: the controller's conflict detection is
 * {@code AlwaysConflictDetection} (spec §8.3's coarse Phase-3 default, with the fine-grained strategy still
 * Phase 4), whose rule is <em>any</em> incoming change against <em>any</em> local pending change. Inside the
 * loop both are non-empty by construction — the pending is what the push is trying to land, and the head having
 * moved is why it was refused — so the first refusal that is not a held lock converts to
 * {@link PushConflictException} rather than to a second attempt.
 *
 * <p><b>So what the workbench gained is commit-first, not rebase-rounds.</b> That is still a real gain and the
 * second case below is why: the old locked {@code sync} ran {@code update()} <em>before</em> its commit every
 * time, so a peer's commit made it conflict even when a plain commit would have landed. The new path tries the
 * commit first and only looks at the head if the server refuses it. Both paths report the same conflict when
 * the head really has moved, so nothing regressed; and the freeze is gone either way, because the whole call is
 * on a worker now whichever branch it takes.
 *
 * <p>If the fine-grained detection ever becomes the default, the rounds become reachable here and
 * {@link #a_moved_head_reports_a_conflict_rather_than_rebasing} is the test that will say so by failing.
 */
class TheWorkbenchSyncAgainstARealServerTest {

    private static final ModelElementId X = ModelElementId.fromString("x-1");
    private static final ModelElementId Y = ModelElementId.fromString("y-1");
    private static final LogMessage LOG = new LogMessage("alice", Instant.parse("2026-11-07T12:00:00Z"), "seed");
    private static final Instant WHEN = Instant.parse("2026-11-07T12:30:00Z");

    private RepositoryHttpServer server;
    private URI baseUri;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured =
                new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).start();
        baseUri = URI.create("http://localhost:" + server.port());
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    /**
     * The ordinary case, and the one the change improves: nobody moved the head, so the commit lands on the
     * first attempt and the loop never asks the server what is incoming.
     */
    @Test
    void an_unmoved_head_lands_on_the_first_attempt_without_an_update() throws Exception {
        RepositoryHttpClient alice = login();
        alice.share("P", seeded(), LOG);
        ProjectSpace space = checkout(alice);
        try {
            space.record(new AttributeOperation(Y, "name", null, "mine"));
            ControllerSyncGateway gateway = new ControllerSyncGateway(alice, space);
            CommitViewModel sync = new CommitViewModel("P", gateway);
            AtomicInteger waits = countingWaits();

            VersionId before = space.baseVersion();

            VersionId landed = sync.push("alice", "my work", before, gateway::update,
                    SyncRetry.defaults().withSleeper(d -> waits.incrementAndGet()), WHEN);

            assertEquals(0, waits.get(), "nothing refused the commit, so the loop had nothing to wait for");
            assertTrue(gateway.pendingCanonized().isEmpty(), "the pending landed and was cleared");
            assertEquals("mine", freshFromServer(alice).element(Y).getAttribute("name"),
                    "and the server has it");
            assertNotEquals(before, landed, "a new version was landed, not the base it was committed onto");
            // A committed space advances itself, which is why the `before` snapshot above is needed at all: the
            // first version of this assertion compared `landed` against space.baseVersion() AFTER the push and
            // failed, because by then they are the same version -- and that equality is worth pinning.
            assertEquals(landed, space.baseVersion(), "and the workspace is now on it");
        } finally {
            space.close();
        }
    }

    /**
     * The moved-head case. <b>This asserts a conflict, not a rebase</b> — see the class note. The assertion is
     * written as the behaviour rather than the mechanism, so that a change in the default conflict detection
     * shows up here as a failure to read rather than as silence.
     */
    @Test
    void a_moved_head_reports_a_conflict_rather_than_rebasing() throws Exception {
        RepositoryHttpClient alice = login();
        alice.share("P", seeded(), LOG);
        ProjectSpace mine = checkout(alice);
        ProjectSpace peer = checkout(alice);
        try {
            mine.record(new AttributeOperation(Y, "name", null, "mine"));

            // A peer lands first, on a DIFFERENT element — so this is not a semantic clash, only a moved head.
            peer.record(new AttributeOperation(X, "name", null, "theirs"));
            VersionId peerVersion = new ControllerSyncGateway(alice, peer).commit(LOG).newVersion();

            ControllerSyncGateway gateway = new ControllerSyncGateway(alice, mine);
            CommitViewModel sync = new CommitViewModel("P", gateway);
            AtomicInteger waits = countingWaits();

            PushConflictException refused = assertThrows(PushConflictException.class,
                    () -> sync.push("alice", "my work", mine.baseVersion(), gateway::update,
                            SyncRetry.defaults().withSleeper(d -> waits.incrementAndGet()), WHEN));

            assertEquals(0, waits.get(),
                    "the loop never got as far as waiting: the stale-base refusal went straight to update(), "
                            + "which conflicted, which ends the loop. A non-zero count here means update() has "
                            + "started merging and the rebase rounds this loop was written for are now reachable "
                            + "-- read the class note, then make this test assert the rounds instead");
            assertTrue(refused.inbox() != null, "the inbox travels so a host can open a merge over it");
            assertNotEquals(peerVersion, mine.baseVersion(),
                    "and this workspace is still on its own base, not silently advanced");
        } finally {
            mine.close();
            peer.close();
        }
    }

    private AtomicInteger countingWaits() {
        return new AtomicInteger();
    }

    private RepositoryHttpClient login() {
        RepositoryHttpClient client = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        client.login("alice", "pw");
        return client;
    }

    private static InMemoryProject seeded() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(X, "Theirs"));
        project.addElement(ModelElement.create(Y, "Mine"));
        return project;
    }

    private ProjectSpace checkout(RepositoryHttpClient client) {
        CheckoutResult checkout = client.checkout("P", Branch.DEFAULT);
        return new ProjectSpace("P", checkout.project(), checkout.version());
    }

    private com.humanfactor.emf.repository.model.Project freshFromServer(RepositoryHttpClient client) {
        return client.checkout("P", Branch.DEFAULT).project();
    }
}
