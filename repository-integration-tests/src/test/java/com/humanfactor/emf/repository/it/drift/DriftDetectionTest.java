package com.humanfactor.emf.repository.it.drift;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.drift.DriftDetectedException;
import com.humanfactor.emf.repository.drift.DriftPolicy;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Option C</b> of {@code docs/design/detecting-model-drift.md}: the client verifies after an update, and a
 * mismatch goes to a policy that decides what happens next.
 *
 * <h2>What the fixture has to fake, and why that is honest here</h2>
 * The divergence these tests inject is <em>out-of-band local corruption</em> — an edit to the client's model that
 * no operation produced. That is not a contrivance to make the test pass; it is precisely the failure class the
 * feature exists for, and the one nothing else in this tree catches. {@code CommitValidator} checks a package
 * against a base, conformance validation checks instances against a metamodel, and the optimistic base check
 * catches staleness. <b>A client whose local state silently diverged, but which still produces operations that
 * apply cleanly to the server's base, commits successfully and propagates the divergence.</b> The only way to
 * write that down as a test is to diverge a replica directly.
 */
class DriftDetectionTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");
    private static final ModelElementId BOOK = ModelElementId.fromString("b1");

    private static Project library(String title) {
        InMemoryProject p = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("title", title);
        p.addElement(book);
        return p;
    }

    /** A server holding a project, and a client space checked out from it. */
    private record Fixture(RepositoryService server, ProjectSpace space, SynchronizationController sync) { }

    private static Fixture fixture() {
        RepositoryService server = new RepositoryService(new InMemoryPersistenceProvider());
        server.share("P", library("Dune"), LOG);
        CheckoutResult checkout = server.checkout("P");
        ProjectSpace space = new ProjectSpace("P", checkout.project(), checkout.version());
        return new Fixture(server, space, new SynchronizationController(server, space));
    }

    /** Advances the server by one commit so the client has something to update to. */
    private static void serverCommits(RepositoryService server, String from, String to) {
        server.commit("P", Branch.DEFAULT,
                new ChangePackage(List.of(new AttributeOperation(BOOK, "title", from, to)), LOG), LOG);
    }

    /**
     * Corrupts the client's model behind the operation layer — the divergence no other check would notice.
     *
     * <p>On a feature the incoming span does <b>not</b> touch, which the first version of this fixture got wrong
     * in an instructive way: corrupting {@code title} and then updating through a span that sets {@code title}
     * meant the update healed the corruption before the check ran, and four tests failed reporting no drift. The
     * fixture was injecting a fault into the one place the very next operation would overwrite.
     */
    private static void corruptLocally(ProjectSpace space, String marker) {
        space.project().element(BOOK).setAttribute("rogue", marker);
    }

    /**
     * <b>The control.</b> An honest client that applied the span verifies clean — and the check really ran.
     *
     * <p>Asserting "no exception" would pass just as well with the detector switched off, which is the vacuity
     * every check in this area has to be written against. So the policy records what it was told, and the test
     * asserts the digests were actually compared by observing that a deliberately corrupted run <em>does</em>
     * reach the same policy.
     */
    @Test
    void anHonestClientVerifiesCleanAfterUpdate() {
        Fixture f = fixture();
        List<String> reports = new ArrayList<>();
        f.sync().withDriftDetection(DriftPolicy.log(reports::add));
        serverCommits(f.server(), "Dune", "Dune Messiah");

        f.sync().update();

        assertEquals(List.of(), reports, "an honest client reported drift");
        assertEquals(ProjectDigest.of(f.server().checkout("P").project()),
                ProjectDigest.of(f.space().project()),
                "the replicas disagree, so this test's 'clean' result is about the wrong thing");
    }

    /**
     * <b>LOG.</b> A diverged client is reported and the update still completes.
     *
     * <p>The right first posture for a detector whose false-positive rate is not yet known in a deployment: one
     * that halts work on its first disagreement gets switched off, and then nothing is looking at all.
     */
    @Test
    void logReportsTheDriftAndCarriesOn() {
        Fixture f = fixture();
        List<String> reports = new ArrayList<>();
        f.sync().withDriftDetection(DriftPolicy.log(reports::add));
        serverCommits(f.server(), "Dune", "Dune Messiah");
        corruptLocally(f.space(), "not what the server has");

        f.sync().update();

        assertEquals(1, reports.size(), "expected exactly one drift report");
        assertTrue(reports.get(0).contains("model drift in P"), reports.get(0));
        assertTrue(reports.get(0).contains("b1.attributes"),
                "the report must name the element and facet that differ, not merely that something does: "
                        + reports.get(0));
        assertTrue(reports.get(0).contains("not what the server has"), reports.get(0));
    }

    /** <b>REFUSE.</b> A deployment that would rather stop than propagate gets an exception carrying the report. */
    @Test
    void refuseRaisesWithTheReportAttached() {
        Fixture f = fixture();
        f.sync().withDriftDetection(DriftPolicy.refuse());
        serverCommits(f.server(), "Dune", "Dune Messiah");
        corruptLocally(f.space(), "diverged");

        DriftDetectedException refused = assertThrows(DriftDetectedException.class, () -> f.sync().update());

        assertEquals("P", refused.report().projectId());
        assertFalse(refused.report().differences().isEmpty(),
                "a refusal with no differences tells an operator their model is wrong and nothing else");
        assertTrue(refused.getMessage().contains("b1.attributes"), refused.getMessage());
    }

    /**
     * <b>REPAIR, and the reason it is the interesting one.</b> The corrupt base is rebuilt from the server and the
     * client's uncommitted work survives.
     *
     * <p>Both halves are asserted, because either alone would be a different and worse feature: a repair that
     * lost pending edits is EMFStore's lossier autocorrect, and one that kept them without actually fixing the
     * base has repaired nothing.
     */
    @Test
    void repairRebuildsTheBaseAndKeepsUncommittedWork() {
        Fixture f = fixture();
        f.sync().withDriftDetection(DriftPolicy.repair());
        serverCommits(f.server(), "Dune", "Dune Messiah");
        f.sync().update();

        // Uncommitted local work: a new element the server has never seen.
        //
        // Recorded AFTER the update, and the reason is a property of the sync layer rather than of this feature:
        // the default AlwaysConflictDetection makes update() return a conflict without applying the span whenever
        // pending work exists, so an update with pending edits never reaches the verification this test is about.
        // The first version of this test recorded the work first and was left asserting against a span that had
        // never been applied.
        ModelElement note = ModelElement.create(ModelElementId.fromString("n1"), "Note");
        note.setAttribute("body", "mine, uncommitted");
        f.space().record(new com.humanfactor.emf.repository.operation.CreateDeleteOperation(List.of(note), false));
        assertTrue(f.space().hasPendingOperations(), "the fixture recorded no pending work to protect");

        corruptLocally(f.space(), "corrupt base");
        f.sync().verifyNoDrift(); // the "after checkout" entry point, which is also the one a repair runs through

        assertEquals("Dune Messiah", f.space().project().element(BOOK).getAttribute("title"),
                "the repair did not leave the client at the server's state");
        assertEquals(null, f.space().project().element(BOOK).getAttribute("rogue"),
                "the corrupt attribute survived the repair, so the base was not actually rebuilt");
        assertTrue(f.space().project().contains(ModelElementId.fromString("n1")),
                "the repair discarded uncommitted work, which is the thing this repair exists not to do");
        assertTrue(f.space().hasPendingOperations(),
                "the pending log was cleared, so the next commit would lose the work that survived in the model");
        assertEquals(ProjectDigest.of(withNote(f.server().checkout("P").project())),
                ProjectDigest.of(f.space().project()),
                "after repair the client should hold exactly the server's state plus its own pending edits");
    }

    private static Project withNote(Project serverState) {
        ModelElement note = ModelElement.create(ModelElementId.fromString("n1"), "Note");
        note.setAttribute("body", "mine, uncommitted");
        serverState.addElement(note);
        return serverState;
    }

    /**
     * With no policy installed nothing is verified — and that is a different state from "verified and agreed".
     *
     * <p>Worth a test because the default is off: if {@code update} threw or reported when no policy was
     * installed, every existing caller would have acquired a behaviour it never asked for, and the feature's
     * whole claim to being free for those who do not want it would be false.
     */
    @Test
    void withNoPolicyNothingIsVerified() {
        Fixture f = fixture();
        serverCommits(f.server(), "Dune", "Dune Messiah");
        corruptLocally(f.space(), "nobody is looking");

        f.sync().update(); // no policy: the corruption travels, silently, exactly as it did before this feature

        assertEquals("nobody is looking", f.space().project().element(BOOK).getAttribute("rogue"),
                "the corruption should still be there — this test is about nothing looking, not about healing");
    }

    /**
     * An endpoint that cannot answer fails loudly rather than passing.
     *
     * <p>This is the assertion that keeps the whole feature honest. The tempting signature for
     * {@code stateDigest} is an {@code Optional}, and an empty one from an endpoint that cannot materialise state
     * is indistinguishable from "no difference" at the call site — after which drift detection is switched on,
     * verifies nothing, and reports success forever. The default throws instead, and this pins that.
     */
    @Test
    void anEndpointThatCannotDigestSaysSoRatherThanPassing() {
        Fixture f = fixture();
        SynchronizationController blind = new SynchronizationController(new NoDigestEndpoint(f.server()), f.space())
                .withDriftDetection(DriftPolicy.log(ignored -> { }));

        UnsupportedOperationException refused =
                assertThrows(UnsupportedOperationException.class, blind::verifyNoDrift);

        assertTrue(refused.getMessage().contains("drift detection"), refused.getMessage());
    }

    /** A sync endpoint with no state-materialising ability — the shape a minimal transport binding has. */
    private record NoDigestEndpoint(RepositoryService delegate)
            implements com.humanfactor.emf.repository.api.RepositoryEndpoint {

        @Override
        public com.humanfactor.emf.repository.version.Version commit(String projectId, String branch,
                VersionId expectedBase, ChangePackage changePackage, LogMessage log, String owner) {
            return delegate.commit(projectId, branch, expectedBase, changePackage, log, owner);
        }

        @Override
        public VersionId headOf(String projectId, String branch) {
            return delegate.headOf(projectId, branch);
        }

        @Override
        public List<com.humanfactor.emf.repository.operation.AbstractOperation> getChanges(
                String projectId, VersionId from, VersionId to) {
            return delegate.getChanges(projectId, from, to);
        }

        @Override
        public com.humanfactor.emf.repository.api.LockToken acquireLock(String projectId, String owner) {
            return delegate.acquireLock(projectId, owner);
        }

        @Override
        public void releaseLock(String projectId, com.humanfactor.emf.repository.api.LockToken token) {
            delegate.releaseLock(projectId, token);
        }
    }
}
