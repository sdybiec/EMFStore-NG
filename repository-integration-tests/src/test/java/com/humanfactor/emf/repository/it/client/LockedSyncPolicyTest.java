package com.humanfactor.emf.repository.it.client;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.FineGrainedConflictDetection;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.merge.MergeChoice;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The policy-taking {@link SynchronizationController#sync(LogMessage, com.humanfactor.emf.repository.merge.HeadlessMergePolicy)}
 * (spec §7.3): a locked update-then-commit that runs the merge <em>inside</em> the lock, so a stale writer's
 * divergence is integrated and committed atomically ({@code MERGED}) where the abort-only {@link
 * SynchronizationController#sync(LogMessage)} returns {@code CONFLICT}. Interactive policies are rejected.
 */
class LockedSyncPolicyTest {

    private static final String P = "proj";
    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId note = ModelElementId.fromString("note");
    private final LogMessage log = new LogMessage("scott", Instant.EPOCH, "msg");

    private RepositoryService server;

    @BeforeEach
    void setUp() {
        server = new RepositoryService(new InMemoryPersistenceProvider());
        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(book, "Book"));
        initial.addElement(ModelElement.create(note, "Note"));
        server.share(P, initial, log);
    }

    private SynchronizationController checkout(String clientId) {
        CheckoutResult co = server.checkout(P);
        ProjectSpace ps = new ProjectSpace(P, co.project(), co.version());
        return new SynchronizationController(server, ps, "trunk", new FineGrainedConflictDetection(), clientId);
    }

    private ApiChangeRecorder recorderFor(SynchronizationController c) {
        ApiChangeRecorder rec = new ApiChangeRecorder();
        rec.install(c.projectSpace());
        return rec;
    }

    @Test
    void staleSyncUnderAPolicyMergesAndCommitsAtomically() {
        SynchronizationController a = checkout("A");
        SynchronizationController b = checkout("B");

        // A moves the head on a disjoint element.
        recorderFor(a).setAttribute(book, "title", "A-book");
        assertTrue(a.commit(log).isCommitted());

        // B is now stale with a disjoint pending edit. The abort-only sync would CONFLICT; with a policy it MERGES.
        recorderFor(b).setAttribute(note, "text", "B-note");
        SyncResult result = b.sync(log, new PreferLocalPolicy());

        assertEquals(SyncResult.Status.MERGED, result.status(), "the stale divergence merged under the lock");
        assertTrue(result.isCommitted());
        assertFalse(result.isConflict());

        // Both edits are at the one server head.
        var head = server.checkout(P).project();
        assertEquals("A-book", head.element(book).getAttribute("title"));
        assertEquals("B-note", head.element(note).getAttribute("text"));
    }

    @Test
    void atHeadSyncUnderAPolicyIsACleanCommit() {
        SynchronizationController b = checkout("B");
        recorderFor(b).setAttribute(note, "text", "B-note");

        SyncResult result = b.sync(log, new PreferLocalPolicy()); // at head: clean fast-forward, no merge

        assertEquals(SyncResult.Status.SYNCED, result.status(), "an at-head policy sync is a clean SYNCED, not MERGED");
        assertTrue(result.isCommitted());
    }

    @Test
    void syncRejectsAnInteractiveMergePolicy() {
        SynchronizationController b = checkout("B");
        recorderFor(b).setAttribute(note, "text", "B-note");

        // Rejected before any lock is taken — it would hold the fleet-wide lock across user prompts.
        assertThrows(IllegalArgumentException.class, () ->
                b.sync(log, new InteractiveMergePolicy(decision -> MergeChoice.ACCEPT_LOCAL)));
    }
}
