package com.humanfactor.emf.repository.it.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.PushConflictException;
import com.humanfactor.emf.repository.client.workspace.SyncNotConvergedException;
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
    // The UNSECURED service, kept so a test can take the project lock under an owner of its choosing. Over the
    // wire it cannot, and this is BY DESIGN rather than an oversight: RepositoryEndpoint's own javadoc says
    // "over an authenticated transport the owner argument to commit / acquireLock is superseded by the caller's
    // authenticated identity", so RepositoryHttpClient#acquireLock sends an empty body and
    // SecuredRepositoryService derives the holder from session.username(). A client asking for a lock "owned by
    // someone else" therefore gets one owned by itself.
    //
    // Written down here because the first version of the lock case below was built on that signature, staged no
    // contention at all, and passed its commit while failing its assertion. The answer was in the interface
    // javadoc the whole time -- which is the cheaper place to look than the three implementation layers I read
    // first.
    private RepositoryService service;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        service = new RepositoryService(new InMemoryPersistenceProvider());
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

    /**
     * A lock held by somebody else <b>exhausts the budget</b>, and the give-up report names the lock.
     *
     * <h2>Why this case exists: it was an argument, and arguments rot</h2>
     * The ledger recorded that "a held lock is the only arm that can exhaust the budget through a default
     * gateway" was an <em>argument from the code</em> rather than an observation — the only coverage was a unit
     * case scripting a gateway that always answers {@code LOCKED}. This is that argument checked against a real
     * server, and the chain it depends on is three links long, each of which a reader would otherwise have to
     * take on trust: {@code RepositoryService.commit} tests {@code locks.heldByOther} and throws
     * {@code CommitRejectedException.locked}; {@code RebasingPush} answers that by waiting <em>without</em>
     * updating, so the loop can actually go round; and the budget therefore runs out instead of leaving as a
     * {@link PushConflictException}.
     *
     * <p>That last link is the one worth having a server for. Every <em>other</em> refusal this loop can get
     * from a default gateway converts to a conflict — see
     * {@link #a_moved_head_reports_a_conflict_rather_than_rebasing} and §9a — so if a held lock did not produce
     * a wait-and-retry, {@link SyncNotConvergedException} would be unreachable from the workbench entirely and
     * the handler's "still busy" branch would be dead code. It is not, and this says so by running it.
     *
     * <h2>What it pins about the message</h2>
     * That the cause <b>travels</b>. {@code RebasingPush} used to throw the last {@code SyncWait.Cause} away, so
     * the workbench's dialog had to guess — and guessed the one cause that cannot produce this exception. The
     * negative assertion is the useful half: a report naming a moved head here would mean the detail is wired to
     * the wrong branch, which is exactly the defect that shipped once already.
     */
    @Test
    void a_lock_held_by_someone_else_exhausts_the_budget_and_the_report_names_the_lock() throws Exception {
        RepositoryHttpClient alice = login();
        alice.share("P", seeded(), LOG);
        ProjectSpace space = checkout(alice);
        try {
            space.record(new AttributeOperation(Y, "name", null, "mine"));
            ControllerSyncGateway gateway = new ControllerSyncGateway(alice, space);
            CommitViewModel sync = new CommitViewModel("P", gateway);

            // Taken on the UNSECURED service on purpose, because that is the only layer that accepts an owner.
            // The commit arrives with owner = session.username() ("alice"), and heldByOther compares the two, so
            // a holder of "a-different-owner" is what makes the refusal LOCKED rather than a no-op. Going
            // through the client instead would take the lock as alice, and alice's own commits are then
            // correctly not blocked -- see the field note above, which is a mistake this test made first.
            LockToken held = service.acquireLock("P", "a-different-owner");
            try {
                SyncNotConvergedException gaveUp = assertThrows(SyncNotConvergedException.class,
                        () -> sync.push("alice", "my work", space.baseVersion(), gateway::update,
                                SyncRetry.immediateAttempts(3), WHEN));

                assertEquals(3, gaveUp.attempts(), "the budget bounds the attempts against a real server too");
                assertTrue(gaveUp.getMessage().contains("the lock was held by"),
                        "the give-up report must name the cause it gave up on; the workbench prints this "
                                + "verbatim: " + gaveUp.getMessage());
                assertTrue(!gaveUp.getMessage().contains("head kept moving"),
                        "and it must not name the other cause — a moved head leaves this loop as a conflict and "
                                + "cannot spend a budget: " + gaveUp.getMessage());
                assertTrue(!gateway.pendingCanonized().isEmpty(),
                        "a refused push must leave the work pending — this is the exception's own promise that "
                                + "nothing was committed and nothing was lost");
            } finally {
                service.releaseLock("P", held);
            }

            // AND THE WORK IS NOT LOST, which is the exception's own promise: "the work is still pending
            // locally and the next push will carry it". Asserted by landing it once the lock is gone, rather
            // than by reading a flag -- a pending list that is non-empty but no longer committable would
            // satisfy the flag and not the promise.
            VersionId landed = sync.push("alice", "my work", space.baseVersion(), gateway::update,
                    SyncRetry.immediateAttempts(3), WHEN);
            assertEquals("mine", freshFromServer(alice).element(Y).getAttribute("name"),
                    "the refused work landed on the very next attempt once the lock was released");
            assertEquals(landed, space.baseVersion(), "and the workspace is on the version it landed");
        } finally {
            space.close();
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
