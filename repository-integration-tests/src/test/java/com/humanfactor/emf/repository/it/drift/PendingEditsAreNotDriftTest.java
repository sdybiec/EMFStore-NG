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
 * <b>Uncommitted work is not drift — and a replica that is genuinely corrupt is still caught while it holds
 * uncommitted work.</b>
 *
 * <p>A drift check asks whether this workspace's <em>base state</em> matches what the server says that version
 * is. It used to digest the <em>working copy</em>, which is the base plus whatever the user has recorded and not
 * yet committed, so it reported drift for every client with unsaved work and named the element they were editing.
 *
 * <p>The first fix for that was to decline the comparison whenever edits were pending. It removed the false
 * alarms and took the detector with them: a client that keeps a draft open — the normal condition of an
 * editor — was never checked at all. <b>Suppressing a check that lies is not the same as making it tell the
 * truth</b>, and the gap between those two is exactly the population this feature was built to protect.
 *
 * <p>{@code SynchronizationController} now reconstructs the base state by undoing the pending operations on a
 * copy, using the {@code reverse()} cancellation contract every operation already owes. So the third test here is
 * the one that matters most: corruption <em>and</em> uncommitted work at the same time, which no previous
 * arrangement of this code could detect.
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
     * <b>The case no previous arrangement could see.</b>
     *
     * <p>A replica corrupted behind the operation layer, held by a client that also has an ordinary uncommitted
     * edit. Comparing the working copy reported drift here — for the wrong reason, and equally for a healthy
     * client. Declining while edits were pending reported nothing — for a client that is genuinely corrupt.
     *
     * <p>Both previous behaviours are indistinguishable from correct on their own test; only holding the two
     * situations side by side separates them. That is what these three tests do together, and why the false-alarm
     * pair above is not sufficient evidence on its own: <b>a detector is characterised by the pair of answers it
     * gives, never by either one alone.</b>
     */
    @Test
    void corruptionIsStillCaughtWhileEditsArePending() {
        Fixture f = fixture();
        editLocally(f.space());
        f.space().project().element(BOOK).setAttribute("rogue", "corrupt"); // no operation produced this

        f.server().commit("P", Branch.DEFAULT,
                new ChangePackage(List.of(new AttributeOperation(BOOK, "pages", null, 100)), LOG), LOG);
        f.sync().update();

        assertEquals(1, f.space().pendingOperations().size(),
                "the edit must still be pending, or this is the already-covered clean case");
        assertFalse(f.reports().isEmpty(),
                "a corrupted replica went unreported because the client happened to have unsaved work — which is "
                        + "the normal condition of an open editor, so the detector would be off precisely when it "
                        + "is needed");
    }

    /** The direct call agrees with the automatic ones, because they now ask the same question of the same state. */
    @Test
    void theDirectCallAgreesWithTheAutomaticOnes() {
        Fixture f = fixture();
        editLocally(f.space());

        assertTrue(f.sync().verifyNoDrift(),
                "verifyNoDrift() still misreads uncommitted work as drift: " + f.reports());
        assertTrue(f.reports().isEmpty(), "a report was produced for a healthy workspace: " + f.reports());
    }
}
