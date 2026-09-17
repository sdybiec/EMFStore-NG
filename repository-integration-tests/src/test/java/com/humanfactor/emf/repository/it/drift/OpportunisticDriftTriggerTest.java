package com.humanfactor.emf.repository.it.drift;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.UpdateSpan;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.drift.DriftPolicy;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.merge.MergeAbortedException;
import com.humanfactor.emf.repository.merge.MergeChoice;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Drift detection triggered by a digest existing, rather than by asking whether one does.</b>
 *
 * <p>The client used to verify after every update by calling {@code stateDigest}, which looks like a cheap
 * question and is not one: it returns a stored digest where option B put one and otherwise <em>resolves the whole
 * model and digests it</em>. Most heads are not snapshots, so the automatic check — the one nobody watches —
 * bought a full server-side materialisation on most updates of every client with detection switched on.
 *
 * <p>Now the head's stored digest travels on {@link UpdateSpan}, free exactly when option B already paid for it,
 * and the client verifies when it arrives. Two things have to be true for that to be an improvement rather than a
 * rearrangement, and neither is self-evident:
 *
 * <ol>
 *   <li>The pushed digest must be <b>the same value</b> the digest route reports. A second way to obtain "the
 *       digest of version v" is a second definition of it, and two definitions of "are these the same model?"
 *       drifting apart is the defect this entire feature exists to detect — reproduced in the mechanism that
 *       detects it.</li>
 *   <li>The check must still <b>fire</b>. A check that quietly stopped running looks exactly like a check that
 *       keeps passing, and this change moved it from unconditional to conditional — which is precisely the edit
 *       that turns a guard into decoration.</li>
 * </ol>
 */
class OpportunisticDriftTriggerTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");
    private static final ModelElementId BOOK = ModelElementId.fromString("b1");

    /** Any total policy will do here; these tests are about whether the check runs, not how it merges. */
    private static final HeadlessMergePolicy PREFER_INCOMING = decision -> MergeChoice.ACCEPT_INCOMING;

    private static Project library(String title) {
        InMemoryProject p = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("title", title);
        p.addElement(book);
        return p;
    }

    /** A server whose snapshot interval is 1, so every version carries a stored digest. */
    private static RepositoryService everyVersionDigested() {
        return new RepositoryService(new VersioningEngine(new InMemoryPersistenceProvider(), 1));
    }

    private static void serverCommits(RepositoryService server, String from, String to) {
        server.commit("P", Branch.DEFAULT,
                new ChangePackage(List.of(new AttributeOperation(BOOK, "title", from, to)), LOG), LOG);
    }

    /**
     * The pushed digest is the same value the route reports — checked against both of the route's two moods.
     *
     * <p>{@code stateDigest} computes when nothing is stored and {@code storedDigest} never does, so a version
     * that has one must produce the identical string through all three paths. If it does not, the span is
     * carrying a second opinion and the client would "verify" against the wrong authority.
     */
    @Test
    void thePushedDigestIsTheSameValueTheRouteReports() {
        RepositoryService server = everyVersionDigested();
        server.share("P", library("Dune"), LOG);
        serverCommits(server, "Dune", "Dune Messiah");

        VersionId head = server.headOf("P", Branch.DEFAULT);
        UpdateSpan span = server.update("P", Branch.DEFAULT, VersionId.of("v0"));

        assertEquals(head, span.head(), "the span named a different head than the branch has");
        assertNotNull(span.headDigest(),
                "at snapshot interval 1 every version stores a digest, so a null here means the span is not "
                        + "carrying what it is supposed to carry and the client silently falls back to the "
                        + "expensive pull");
        assertEquals(server.stateDigest("P", head), span.headDigest(),
                "the digest pushed with the span differs from the one the route computes for the same version — "
                        + "two definitions of the same value, which is the defect this feature detects, in the "
                        + "feature itself");
        assertEquals(server.storedDigest("P", head), span.headDigest(),
                "the pushed digest differs from what is actually stored on the version");
        assertEquals(ProjectDigest.of(server.checkout("P").project()), span.headDigest(),
                "the pushed digest is not the digest of the state the server would hand a client");
    }

    /**
     * A version with no stored digest pushes null, and null is not an error.
     *
     * <p>The distinction the whole change rests on: "no digest stored here" is ordinary under option B, and must
     * not be reachable only as an exception or an empty string that some caller reads as agreement.
     */
    @Test
    void aVersionWithoutAStoredDigestPushesNullRatherThanComputingOne() {
        // Interval 25 with two versions: the head is mid-interval, so nothing was stored for it.
        RepositoryService server = new RepositoryService(
                new VersioningEngine(new InMemoryPersistenceProvider(), 25));
        server.share("P", library("Dune"), LOG);
        serverCommits(server, "Dune", "Dune Messiah");

        VersionId head = server.headOf("P", Branch.DEFAULT);
        assertNull(server.storedDigest("P", head), "this fixture needs a head with no stored digest");
        assertNull(server.update("P", Branch.DEFAULT, VersionId.of("v0")).headDigest(),
                "the span computed a digest for a version that has none — which is the expensive call this "
                        + "field exists to avoid, moved rather than removed");

        // And the expensive form still answers, because it computes. That contrast is the point of having both.
        assertNotNull(server.stateDigest("P", head),
                "stateDigest must still answer for a version with no stored digest; it is the paid-for route");
    }

    /**
     * The check still fires — proven by a replica that has been corrupted behind the operation layer.
     *
     * <p>Asserting "no drift reported" on an honest client would pass equally well with the detector switched
     * off, which is the vacuity this area is written against. So the positive case is the one asserted: a
     * corrupted replica updating against a server that pushes a digest must reach the policy.
     */
    @Test
    void aCorruptedReplicaIsCaughtWithoutAskingTheServerForADigest() {
        RepositoryService server = everyVersionDigested();
        server.share("P", library("Dune"), LOG);
        CheckoutResult checkout = server.checkout("P");
        ProjectSpace space = new ProjectSpace("P", checkout.project(), checkout.version());

        List<String> reports = new ArrayList<>();
        SynchronizationController sync = new SynchronizationController(server, space)
                .withDriftDetection(DriftPolicy.log(reports::add));

        space.project().element(BOOK).setAttribute("rogue", "corrupt"); // a divergence no operation produced
        serverCommits(server, "Dune", "Dune Messiah");
        sync.update();

        assertFalse(reports.isEmpty(),
                "the corrupted replica updated and nothing reported drift, so the opportunistic check is not "
                        + "running at all — a conditional check that never fires is indistinguishable from one "
                        + "that always passes");
        space.close();
    }

    /**
     * <b>The two modes differ, and they differ in the direction each advertises.</b>
     *
     * <p>One fixture, one corruption, one server that stores no digest for the head — and opposite outcomes. This
     * is the assertion that makes the opt-in real: without it, "opportunistic" could be a synonym for the default
     * and nobody would notice until a deployment that believed it was checking after every update found out it
     * was not.
     *
     * <p>The thorough arm proves the guarantee was <em>preserved</em>, which matters more than the new mode
     * working. Pushing the digest onto the span was an optimisation; if it had quietly turned every default
     * deployment's post-update check into "only when convenient", that would be a silent weakening of a safety
     * property — and a check that stopped running looks exactly like one that keeps passing.
     */
    @Test
    void thoroughStillChecksWithoutAPushedDigestAndOpportunisticDoesNot() {
        for (boolean opportunistic : new boolean[] {false, true}) {
            // Interval 25, two versions: the head is mid-interval, so the span carries no digest.
            RepositoryService server = new RepositoryService(
                    new VersioningEngine(new InMemoryPersistenceProvider(), 25));
            server.share("P", library("Dune"), LOG);
            CheckoutResult checkout = server.checkout("P");
            ProjectSpace space = new ProjectSpace("P", checkout.project(), checkout.version());

            List<String> reports = new ArrayList<>();
            SynchronizationController sync = new SynchronizationController(server, space);
            if (opportunistic) {
                sync.withOpportunisticDriftDetection(DriftPolicy.log(reports::add));
            } else {
                sync.withDriftDetection(DriftPolicy.log(reports::add));
            }

            space.project().element(BOOK).setAttribute("rogue", "corrupt");
            serverCommits(server, "Dune", "Dune Messiah");
            sync.update();

            assertNull(server.storedDigest("P", server.headOf("P", Branch.DEFAULT)),
                    "this fixture needs a head with no stored digest, or it proves nothing about either mode");
            if (opportunistic) {
                assertTrue(reports.isEmpty(),
                        "the opportunistic mode paid for a digest the server had not stored — it is supposed to "
                                + "skip, and falling back is the cost this mode exists to refuse");
            } else {
                assertFalse(reports.isEmpty(),
                        "the default mode stopped checking when no digest was pushed. That is a silent weakening "
                                + "of a guarantee a deployment already had: it asked to be checked after every "
                                + "update and would go on believing it was");
            }
        }
    }

    /**
     * <b>The merge overload is checked too — it used to be checked not at all.</b>
     *
     * <p>{@code update(HeadlessMergePolicy)} had no drift check on any of its three outcomes, so a client that
     * routed through it was unverified on code paths where the plain {@code update()} would have verified. Which
     * overload a caller picks is a statement about how conflicts should be handled, not about whether its replica
     * is checked, and nothing made that difference visible.
     *
     * <p>This is the clean branch: no local edits to merge, so the merge overload is doing an ordinary update and
     * is asserted to catch an ordinary corruption.
     */
    @Test
    void theMergeOverloadChecksTheCleanUpdateItPerforms() {
        RepositoryService server = everyVersionDigested();
        server.share("P", library("Dune"), LOG);
        CheckoutResult checkout = server.checkout("P");
        ProjectSpace space = new ProjectSpace("P", checkout.project(), checkout.version());

        List<String> reports = new ArrayList<>();
        SynchronizationController sync = new SynchronizationController(server, space)
                .withDriftDetection(DriftPolicy.log(reports::add));

        space.project().element(BOOK).setAttribute("rogue", "corrupt");
        serverCommits(server, "Dune", "Dune Messiah");
        sync.update(PREFER_INCOMING);

        assertTrue(space.pendingOperations().isEmpty(),
                "this test means to exercise the no-local-change branch of the merge overload");
        assertFalse(reports.isEmpty(),
                "the merge overload applied a span to a corrupted replica and checked nothing — the drift check "
                        + "is still tied to which update method the caller happened to call");
        space.close();
    }

    /**
     * <b>And a successful merge is not reported as drift.</b>
     *
     * <p>The trap in adding a check here: after a rebase the working copy is head <em>plus</em> the merged
     * re-expression of the local edits, so it is supposed to differ from the server's head. A check that compared
     * anyway would fire on every successful merge — turning a feature that finds corrupted replicas into one that
     * cries wolf on the ordinary happy path, which is how a detector gets switched off for good.
     *
     * <p>It does not need special handling, and this test is the claim that it does not: the rebase leaves the
     * merged operations pending, and the check declines while edits are pending.
     */
    @Test
    void aSuccessfulMergeIsNotReportedAsDrift() {
        RepositoryService server = everyVersionDigested();
        server.share("P", library("Dune"), LOG);
        CheckoutResult checkout = server.checkout("P");
        ProjectSpace space = new ProjectSpace("P", checkout.project(), checkout.version());

        List<String> reports = new ArrayList<>();
        SynchronizationController sync = new SynchronizationController(server, space)
                .withDriftDetection(DriftPolicy.log(reports::add));

        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        recorder.setAttribute(BOOK, "pages", 100); // a local edit on a feature the incoming span does not touch
        serverCommits(server, "Dune", "Dune Messiah");

        sync.update(PREFER_INCOMING);

        assertFalse(space.pendingOperations().isEmpty(),
                "this test means to exercise the merged branch, which leaves the rebased edits pending");
        assertTrue(reports.isEmpty(),
                "a successful merge was reported as model drift: " + reports + " — the working copy is head plus "
                        + "the merged local edits and is meant to differ, so this fires on every happy-path merge");
        space.close();
    }

    /**
     * {@code resolve} checks the one outcome where a comparison means anything.
     *
     * <p>Its trivial-merge case — nothing incoming to reconcile, nothing pending — leaves the workspace on a
     * clean base, which is exactly the state a digest can speak about.
     */
    @Test
    void resolveChecksTheCleanOutcome() {
        RepositoryService server = everyVersionDigested();
        server.share("P", library("Dune"), LOG);
        CheckoutResult checkout = server.checkout("P");
        ProjectSpace space = new ProjectSpace("P", checkout.project(), checkout.version());

        List<String> reports = new ArrayList<>();
        SynchronizationController sync = new SynchronizationController(server, space)
                .withDriftDetection(DriftPolicy.log(reports::add));

        space.project().element(BOOK).setAttribute("rogue", "corrupt");
        sync.resolve(PREFER_INCOMING);

        assertFalse(reports.isEmpty(),
                "resolve() reconciled a corrupted replica and checked nothing — the drift check is still tied to "
                        + "which method the caller happened to call");
        space.close();
    }

    /**
     * <b>An aborted merge is not drift, and this is the case that would have produced one.</b>
     *
     * <p>On abort the workspace is left untouched on its <em>old base</em>, while the digest the span carried
     * describes the server's <em>head</em>. The obvious placement of a check in {@code resolve} — one call before
     * the return — compares those two and reports drift on a replica whose only condition is being behind, which
     * is the normal state of every client between updates.
     *
     * <p>What prevents it is the version pairing: {@code verifyIfFree} is told which version the digest describes
     * and declines when the workspace is not at it. Disabling that line fails this test.
     *
     * <p><b>It did not always.</b> While the check declined whenever edits were pending, that earlier guard
     * covered this case first — an abort implies pending edits, since a merge with nothing pending has no
     * decisions to abort on — and injection showed the version pairing prevented nothing. An earlier draft of
     * this comment credited it anyway, which made a green test evidence for a claim it could not support.
     * Deleting that workaround, once base-state comparison made it unnecessary, left the version pairing holding
     * this case alone.
     *
     * <p>Worth stating because the conclusion reversed twice without the line changing: <b>whether a guard is
     * load-bearing is a property of the code around it, not of the guard</b>, so it is worth re-asking after any
     * change that removes one of its neighbours.
     */
    @Test
    void anAbortedResolveIsNotReportedAsDrift() {
        RepositoryService server = everyVersionDigested();
        server.share("P", library("Dune"), LOG);
        CheckoutResult checkout = server.checkout("P");
        ProjectSpace space = new ProjectSpace("P", checkout.project(), checkout.version());

        List<String> reports = new ArrayList<>();
        SynchronizationController sync = new SynchronizationController(server, space)
                .withDriftDetection(DriftPolicy.log(reports::add));

        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        recorder.setAttribute(BOOK, "title", "My draft"); // conflicts with the incoming title change
        serverCommits(server, "Dune", "Dune Messiah");

        MergeResult result = sync.resolve(decision -> {
            throw new MergeAbortedException("the user cancelled");
        });

        assertTrue(result.isAborted(), "this test needs an aborted merge to exercise the untouched-workspace path");
        assertEquals(checkout.version(), space.baseVersion(),
                "an aborted merge must leave the workspace on its old base — otherwise this is testing something "
                        + "other than the version mismatch it is named for");
        assertTrue(reports.isEmpty(),
                "an aborted merge reported drift: " + reports + " — the workspace sat on its old base and was "
                        + "compared against the head's digest, so every client that is merely behind is corrupt");
        space.close();
    }

    /**
     * The idle client is checked too, which it never used to be.
     *
     * <p>{@code update()} returns early when the head has not moved, and that early return came before the drift
     * check — so a client polling an unchanged project verified nothing, indefinitely. That is the replica whose
     * local state has had the longest to rot with nothing overwriting it.
     */
    @Test
    void anIdleClientOnAnUnchangedProjectIsStillChecked() {
        RepositoryService server = everyVersionDigested();
        server.share("P", library("Dune"), LOG);
        CheckoutResult checkout = server.checkout("P");
        ProjectSpace space = new ProjectSpace("P", checkout.project(), checkout.version());

        List<String> reports = new ArrayList<>();
        SynchronizationController sync = new SynchronizationController(server, space)
                .withDriftDetection(DriftPolicy.log(reports::add));

        space.project().element(BOOK).setAttribute("rogue", "corrupt");
        sync.update(); // the server has not moved: no span, nothing applied

        assertTrue(space.baseVersion().equals(checkout.version()),
                "this fixture is meant to exercise the up-to-date path and the base moved");
        assertFalse(reports.isEmpty(),
                "an idle client on an unchanged project reported no drift while holding a corrupted model — the "
                        + "up-to-date early return is skipping the check again");
        space.close();
    }
}
