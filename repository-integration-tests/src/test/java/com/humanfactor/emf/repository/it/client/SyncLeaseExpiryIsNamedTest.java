package com.humanfactor.emf.repository.it.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncLeaseExpiredException;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.lock.LockManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.api.UpdateSpan;
import com.humanfactor.emf.repository.client.FineGrainedConflictDetection;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.validate.Violation;
import com.humanfactor.emf.repository.version.Branch;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * A sync that outlives its lease says so, instead of reporting that the project is locked.
 *
 * <h2>What this adds to the characterization it builds on</h2>
 * {@code HundredClientContentionBenchmarkTest#aSyncThatOutlivesItsLeaseIsRefusedRatherThanLettingTwoWritersIn}
 * pins that the failure is <b>safe</b> — the slow client is refused rather than committing against a project
 * someone else now owns. This pins that it is also <b>legible</b>. Safe-but-anonymous is how a fault survives in
 * production: the symptom is wasted work and churn, and the message a caller saw was "the project is locked",
 * which is what an ordinary contended client sees on a perfectly healthy system.
 *
 * <h2>Why the diagnosis is a proof and not a heuristic</h2>
 * A {@code LOCKED} refusal on its own is ambiguous — it could be a peer holding the lock, or this client's own
 * lease having lapsed. Inside {@code sync} it cannot be the first: the caller holds the lock across the whole
 * block, and the server's {@code heldByOther} check is false for the owner. So being told the project is locked
 * <em>there</em> has exactly one cause. No clocks are compared, which matters because the lease is an absolute
 * server-side stamp and the client's clock need not agree with it.
 */
class SyncLeaseExpiryIsNamedTest {

    private static final String P = "slow";
    private static final ModelElementId DOC = ModelElementId.fromString("doc-1");

    private static LogMessage log(String who) {
        return new LogMessage(who, Instant.EPOCH, "edit");
    }

    private static InMemoryProject seed() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(DOC, "Doc"));
        return p;
    }

    /**
     * The slow client's own lease lapses mid-sync, and the exception names that rather than the symptom.
     *
     * <p>Driven with an explicit short lease through {@link LockManager#acquire(String, String, long, long)} —
     * the injectable seam the manager documents — so the whole thing runs in about a second rather than the
     * thirty-one a real lease would need.
     */
    @Test
    void aSyncThatOutlivesItsLeaseSaysSoRatherThanReportingAGenericLock() throws Exception {
        LockManager locks = new LockManager().withLeaseMillis(400);
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider()).withLockManager(locks);
        service.share(P, seed(), log("seed"));

        CheckoutResult co = service.checkout(P);
        ProjectSpace space = new ProjectSpace(P, co.project(), co.version());
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        recorder.setAttribute(DOC, "title", "slow client's work");

        // The stall is injected at the endpoint seam rather than by subclassing the controller (which is final,
        // and rightly so). This models the real shape: a slow update against a large model on a slow store, with
        // the lease lapsing underneath it while the client is still working.
        RepositoryEndpoint stalling = new DelegatingEndpoint(service) {
            @Override
            public UpdateSpan update(String projectId, String branch, VersionId base) {
                sleep(600); // longer than the 400 ms lease
                locks.acquire(P, "fast-client"); // another client takes the project the moment it lapses
                return super.update(projectId, branch, base);
            }
        };
        SynchronizationController slow = new SynchronizationController(stalling, space, Branch.DEFAULT,
                new FineGrainedConflictDetection(), "slow-client");

        SyncLeaseExpiredException expired = assertThrows(SyncLeaseExpiredException.class,
                () -> slow.sync(log("slow-client")),
                "a sync whose lease lapsed reported something other than a lease expiry, so the fault that "
                        + "silently wastes a client's merge work is indistinguishable from ordinary contention");

        assertEquals(P, expired.projectId());
        assertTrue(expired.heldFor().toMillis() >= 400,
                "the reported hold must be at least the lease it outlived, or it cannot be compared against the "
                        + "configured lease to decide whether to widen it: " + expired.heldFor().toMillis() + " ms");
        assertTrue(expired.getCause() instanceof CommitRejectedException,
                "the underlying refusal must be kept as the cause — the diagnosis is a better name for it, not a "
                        + "replacement for the evidence");

        // The half that matters most: nothing was committed, and the work is still here to retry.
        assertEquals(co.version(), service.headOf(P, Branch.DEFAULT),
                "the server head moved, so this was not the lost-lease case at all");
        assertTrue(space.hasPendingOperations(),
                "the slow client's edits must survive a refused sync — they are the only copy");
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while modelling a slow sync", e);
        }
    }

    /** Forwards every endpoint call to a real service, so a subclass overrides only the one it wants to slow. */
    private static class DelegatingEndpoint implements RepositoryEndpoint {
        private final RepositoryService delegate;

        DelegatingEndpoint(RepositoryService delegate) {
            this.delegate = delegate;
        }

        @Override public Version commit(String projectId, String branch, VersionId expectedBase,
                com.humanfactor.emf.repository.change.ChangePackage cp, LogMessage log, String owner) {
            return delegate.commit(projectId, branch, expectedBase, cp, log, owner);
        }

        @Override public Version commit(String projectId, String branch, VersionId expectedBase,
                com.humanfactor.emf.repository.change.ChangePackage cp, LogMessage log, String owner,
                com.humanfactor.emf.repository.protocol.CommitToken token) {
            return delegate.commit(projectId, branch, expectedBase, cp, log, owner, token);
        }

        @Override public VersionId headOf(String projectId, String branch) {
            return delegate.headOf(projectId, branch);
        }

        @Override public UpdateSpan update(String projectId, String branch, VersionId base) {
            return delegate.update(projectId, branch, base);
        }

        @Override public LockToken acquireLock(String projectId, String owner) {
            return delegate.acquireLock(projectId, owner);
        }

        @Override public void releaseLock(String projectId, LockToken token) {
            delegate.releaseLock(projectId, token);
        }

        @Override public java.util.List<com.humanfactor.emf.repository.operation.AbstractOperation> getChanges(
                String projectId, VersionId from, VersionId to) {
            return delegate.getChanges(projectId, from, to);
        }
    }

    /**
     * The anti-vacuity control: a refusal that is <em>not</em> a lost lease keeps its own name.
     *
     * <h2>What the first version of this control failed to control</h2>
     * It drove a plain {@code commit} against a project another client held — which never reaches the code under
     * test, because the diagnosis lives inside {@code sync}. Broadening the guard to rename every non-committed
     * result a lease expiry left that version green, so it was proving nothing.
     *
     * <p>This drives the conformance gate instead: it fails <em>inside</em> the locked section, on the same path,
     * and is genuinely reachable — unlike a stale base, which under a live lease cannot happen at all, since the
     * server refuses every other owner's commit while the lock is held. What must survive is that the caller is
     * told what to fix rather than told to look at its lease.
     */
    @Test
    void aRefusalThatIsNotALostLeaseKeepsItsOwnName() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share(P, seed(), log("seed"));

        CheckoutResult co = service.checkout(P);
        ProjectSpace space = new ProjectSpace(P, co.project(), co.version());
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        recorder.setAttribute(DOC, "title", "does not conform");

        SynchronizationController gated = new SynchronizationController(service, space)
                .withPreCommitValidator(project -> List.of(
                        Violation.element("TITLE_TOO_LONG", DOC.value(), "the title is not allowed")));

        RuntimeException failure = assertThrows(RuntimeException.class, () -> gated.sync(log("gated")));
        assertFalse(failure instanceof SyncLeaseExpiredException,
                "a commit refused by the conformance gate was reported as a lost lock lease, which sends the "
                        + "caller to widen a lease when what it needs is to fix the model. Was: " + failure);
        assertTrue(failure.getMessage().contains("TITLE_TOO_LONG"),
                "the refusal must carry what to fix: " + failure.getMessage());
    }
}
