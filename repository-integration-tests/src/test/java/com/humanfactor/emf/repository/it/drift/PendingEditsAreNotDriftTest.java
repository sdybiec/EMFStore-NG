package com.humanfactor.emf.repository.it.drift;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ConflictDetection;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.drift.DriftPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Uncommitted work is not drift, and the automatic checks must not say it is.</b>
 *
 * <p>The digest a drift check compares is of the <em>working copy</em>, against the server's digest for the
 * version that copy is <em>based on</em>. With pending operations recorded those two are supposed to differ — the
 * local model is the base plus the user's uncommitted edits — so comparing them reports drift, names the element
 * being edited, and is wrong every time.
 *
 * <p>This was found by probe, not by reasoning, and the reasoning had been wrong in both directions first: the
 * automatic path looked safe because a recorded edit plus an update produced no report at all, which turned out
 * to be the default {@code AlwaysConflictDetection} returning a conflict <em>before</em> the check ran. The check
 * was not passing; it was not happening. A deployment with real conflict detection — editing offline, then
 * updating, which is the flow the whole feature exists for — reaches it.
 *
 * <p>So these two tests pin opposite things, and both are needed: the automatic path declines to compare while
 * edits are pending, and the direct call still answers honestly, because a skipped check returning "agreed" is
 * the vacuity this area is written against and must not spread further than it has to.
 */
class PendingEditsAreNotDriftTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");
    private static final ModelElementId BOOK = ModelElementId.fromString("b1");

    /** Real conflict detection: an incoming span touching another feature is not a conflict. */
    private static final ConflictDetection NO_CONFLICT = new ConflictDetection() {
        @Override
        public boolean hasConflict(List<AbstractOperation> incoming, List<AbstractOperation> pending) {
            return false;
        }
    };

    private record Fixture(RepositoryService server, ProjectSpace space,
                           SynchronizationController sync, List<String> reports) { }

    private static Fixture fixture() {
        // Interval 1, so every version stores a digest and the span always carries one — the configuration in
        // which the opportunistic check actually runs, which is where a false positive would land.
        RepositoryService server = new RepositoryService(
                new VersioningEngine(new InMemoryPersistenceProvider(), 1));
        InMemoryProject p = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("title", "Dune");
        p.addElement(book);
        server.share("P", p, LOG);

        CheckoutResult checkout = server.checkout("P");
        ProjectSpace space = new ProjectSpace("P", checkout.project(), checkout.version());
        List<String> reports = new ArrayList<>();
        SynchronizationController sync = new SynchronizationController(
                server, space, Branch.DEFAULT, NO_CONFLICT, "client-1")
                .withDriftDetection(DriftPolicy.log(reports::add));
        return new Fixture(server, space, sync, reports);
    }

    /** One ordinary recorded edit, left uncommitted, as any user would have while working. */
    private static void editLocally(ProjectSpace space) {
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        recorder.setAttribute(BOOK, "title", "My draft");
    }

    @Test
    void anUpdateWithUncommittedEditsDoesNotReportDrift() {
        Fixture f = fixture();
        editLocally(f.space());
        f.server().commit("P", Branch.DEFAULT,
                new ChangePackage(List.of(new AttributeOperation(BOOK, "pages", null, 100)), LOG), LOG);

        f.sync().update();

        assertEquals(1, f.space().pendingOperations().size(),
                "this fixture needs the edit to still be pending, or it is not testing anything");
        assertTrue(f.reports().isEmpty(),
                "an uncommitted local edit was reported as model drift: " + f.reports()
                        + " — the user's own unsaved work, named back to them as corruption");
    }

    @Test
    void anIdlePollWithUncommittedEditsDoesNotReportDrift() {
        Fixture f = fixture();
        editLocally(f.space());

        f.sync().update(); // the server has not moved: the up-to-date path

        assertTrue(f.reports().isEmpty(),
                "the up-to-date path reported drift for uncommitted work: " + f.reports()
                        + " — a poll that says nothing changed has just called the user's draft a divergence");
    }

    /**
     * The direct call still answers what the comparison produces, and what it produces is a false positive.
     *
     * <p>Asserted rather than fixed, because it is a live defect in a public method and this records it precisely:
     * {@code verifyNoDrift()} compares a working copy against a base version and cannot distinguish "this replica
     * is corrupt" from "this user has unsaved work". The automatic callers now decline that comparison; a caller
     * who invokes it directly gets the truthful — and wrong — answer rather than this class quietly deciding the
     * question was not worth putting. <b>If this test ever starts failing because the method was fixed, delete it
     * and say so</b>; a test asserting a defect is a debt marker, not a specification.
     */
    @Test
    void theDirectCallStillMisreadsUncommittedWorkAsDrift() {
        Fixture f = fixture();
        editLocally(f.space());

        assertFalse(f.sync().verifyNoDrift(),
                "verifyNoDrift() no longer misreads pending edits as drift — if that was fixed deliberately, "
                        + "this test has served its purpose and should be removed along with the guard in "
                        + "SynchronizationController.comparingWouldBeMeaningless()");
        assertFalse(f.reports().isEmpty(), "the policy was not reached at all, so this test proves nothing");
    }
}
