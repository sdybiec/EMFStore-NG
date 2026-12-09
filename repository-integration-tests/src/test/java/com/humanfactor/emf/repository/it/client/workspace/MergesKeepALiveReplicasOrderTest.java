package com.humanfactor.emf.repository.it.client.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.StructuredEmfProject;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.merge.PreferIncomingPolicy;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;

import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAnnotation;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.ExtendedMetaData;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * <b>A live replica's edit, carried across the other user's commit, gives head and every replica the same model</b> —
 * one deterministic two-user case for each of the three ordering defects that only the live property test caught.
 *
 * <h2>Why they need tests of their own</h2>
 * The design ledger's entry of 2026-12-09 on opposite references fixed five defects in how a live (workbench) model
 * applies operations. Two have scripted guards in {@link TheRecorderHandlesOppositeReferencesTest}. The other three
 * were caught only by {@link ALiveJournaledReplicaReopensAsItWasTest} at particular seeds, so a change that moved its
 * random path could have moved the catch away with nothing failing. Each case here is the smallest sequence that shows
 * one of them:
 * <ul>
 *   <li><b>A merge keeps both halves of a pair.</b> The replica inserts {@code p1} at the head of {@code p3}'s mentees,
 *       taking it from {@code p2}. EMF records three operations, and on a live model the first already writes the
 *       others' ends, so the merge's re-apply used to drop them as no-ops and head got half the pair.</li>
 *   <li><b>A set to the value already held changes nothing.</b> The replica sets {@code p1}'s mentor to {@code p0}
 *       while the other user gives {@code p0} a mentee. Re-applied after the merge, the set finds the value already
 *       there; it used to clear and re-add it, moving {@code p1} to the end of {@code p0}'s mentees on the live model
 *       only.</li>
 *   <li><b>A batch that nets to nothing does not outlive an update.</b> The replica moves a feature-map entry and back
 *       while the other user inserts one before it. The update used to fast-forward past the pair and leave it
 *       pending, where against the new head it moves the wrong entry.</li>
 * </ul>
 *
 * <p>The many-to-many pair {@code likes}/{@code likedBy} has the same cases where it can: an insert at a position, from
 * either end, must reach head with both ends; a reorder of one end, carried across the merge, must leave the other
 * end's order alone; and an add and its remove must not outlive an update. A set to the value already held has no
 * many-to-many form, because neither end is a single reference.
 *
 * <p>The single-with-single pair {@code left}/{@code right} has two: a target taken from its partner must reach head
 * with all three ends that moved, and a set and its reversal must not outlive an update. A reorder has no form there,
 * and a set to the value already held has one that cannot show the defect: with no list on the far end, a clear and
 * a re-set land where they started. That case is kept, and the design ledger records which injections it survives.
 *
 * <p>And a genuine conflict on one end of a pair, resolved either way: the replica moves {@code p0}'s left to
 * {@code p3} while the other user gives {@code p3} to {@code p4}, or moves {@code p1} to mentor {@code p0} while the
 * other user moves it to {@code p3}. Whichever side wins, head must hold whole pairs, which until 2026-12-09 it did
 * not under either policy.
 *
 * <h2>What is asserted</h2>
 * After the replica's sync: head equals the replica, a third live user who takes the update equals head, the named
 * ends and orders are the ones the neutral model gives, and whatever the replica still holds pending, replayed onto
 * head, gives the replica's model.
 */
class MergesKeepALiveReplicasOrderTest {

    private static final LogMessage LOG = new LogMessage("test", Instant.EPOCH, "edit");
    private static final String PROJECT = "merge-order";

    private static final EPackage PKG;
    private static final EClass CLUB;
    private static final EClass PERSON;
    private static final EAttribute NAME;
    private static final EReference MEMBERS;
    private static final EReference MENTOR;
    private static final EReference MENTEES;
    private static final EReference LIKES;
    private static final EReference LEFT;
    private static final EReference RIGHT;
    private static final EReference LIKED_BY;
    private static final EAttribute MIXED;
    private static final EAttribute NOTE;

    static {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        PKG = f.createEPackage();
        PKG.setName("order");
        PKG.setNsURI("http://example.org/merge-order");
        PKG.setNsPrefix("order");
        PERSON = f.createEClass();
        PERSON.setName("Person");
        CLUB = f.createEClass();
        CLUB.setName("Club");
        PKG.getEClassifiers().addAll(List.of(PERSON, CLUB));
        NAME = f.createEAttribute();
        NAME.setName("name");
        NAME.setEType(EcorePackage.Literals.ESTRING);
        MENTOR = f.createEReference();
        MENTOR.setName("mentor");
        MENTOR.setEType(PERSON);
        MENTEES = f.createEReference();
        MENTEES.setName("mentees");
        MENTEES.setEType(PERSON);
        MENTEES.setUpperBound(-1);
        MENTOR.setEOpposite(MENTEES);
        MENTEES.setEOpposite(MENTOR);
        LIKES = f.createEReference();
        LIKES.setName("likes");
        LIKES.setEType(PERSON);
        LIKES.setUpperBound(-1);
        LIKED_BY = f.createEReference();
        LIKED_BY.setName("likedBy");
        LIKED_BY.setEType(PERSON);
        LIKED_BY.setUpperBound(-1);
        LIKES.setEOpposite(LIKED_BY);
        LIKED_BY.setEOpposite(LIKES);
        LEFT = f.createEReference();
        LEFT.setName("left");
        LEFT.setEType(PERSON);
        RIGHT = f.createEReference();
        RIGHT.setName("right");
        RIGHT.setEType(PERSON);
        LEFT.setEOpposite(RIGHT);
        RIGHT.setEOpposite(LEFT);
        PERSON.getEStructuralFeatures().addAll(List.of(NAME, MENTOR, MENTEES, LIKES, LIKED_BY, LEFT, RIGHT));
        MEMBERS = f.createEReference();
        MEMBERS.setName("members");
        MEMBERS.setEType(PERSON);
        MEMBERS.setUpperBound(-1);
        MEMBERS.setContainment(true);
        MIXED = f.createEAttribute();
        MIXED.setName("mixed");
        MIXED.setEType(EcorePackage.Literals.EFEATURE_MAP_ENTRY);
        MIXED.setUpperBound(-1);
        annotate(MIXED, "kind", "group");
        NOTE = f.createEAttribute();
        NOTE.setName("note");
        NOTE.setEType(EcorePackage.Literals.ESTRING);
        NOTE.setUpperBound(-1);
        NOTE.setVolatile(true);
        NOTE.setTransient(true);
        NOTE.setDerived(true);
        annotate(NOTE, "group", "#mixed");
        CLUB.getEStructuralFeatures().addAll(List.of(MEMBERS, MIXED, NOTE));
    }

    private static void annotate(EStructuralFeature feature, String key, String value) {
        EAnnotation a = EcoreFactory.eINSTANCE.createEAnnotation();
        a.setSource(ExtendedMetaData.ANNOTATION_URI);
        a.getDetails().put(key, value);
        feature.getEAnnotations().add(a);
    }

    @Test
    void aMergeKeepsBothHalvesOfAPair() {
        RepositoryService service = shared();
        LiveUser replica = new LiveUser(service);
        LiveUser other = new LiveUser(service);
        LiveUser reader = new LiveUser(service);

        replica.list(3, MENTEES).add(0, replica.at(1)); // takes p1 from p2: three operations, one per end that moves
        other.at(0).eSet(NAME, "renamed");               // unrelated, so the replica's commit has to merge
        commit(other);
        sync(replica);

        Project head = agreeing(service, replica, reader);
        assertEquals(List.of("p3"), references(head, "p1", "mentor"), "p1's mentor at head");
        assertEquals(List.of("p1", "p4"), references(head, "p3", "mentees"), "p3's mentees at head");
        assertEquals(List.of(), references(head, "p2", "mentees"), "p2's mentees at head");
    }

    @Test
    void aSetToTheValueAlreadyHeldChangesNothing() {
        RepositoryService service = shared();
        LiveUser replica = new LiveUser(service);
        LiveUser other = new LiveUser(service);
        LiveUser reader = new LiveUser(service);

        replica.at(1).eSet(MENTOR, replica.at(0));       // from p2 to p0, whose mentees are empty
        other.at(4).eSet(MENTOR, other.at(0));           // the other user gives p0 a mentee first
        commit(other);
        sync(replica);

        Project head = agreeing(service, replica, reader);
        assertEquals(List.of("p1", "p4"), references(head, "p0", "mentees"), "p0's mentees at head");
    }

    @ParameterizedTest(name = "{0}, keeping {1}")
    @CsvSource({"left, local", "left, incoming", "mentor, local", "mentor, incoming"})
    void aResolvedConflictOnOneEndKeepsEveryPairWhole(String pairing, String winner) {
        RepositoryService service = shared();
        LiveUser replica = new LiveUser(service);
        LiveUser other = new LiveUser(service);
        LiveUser reader = new LiveUser(service);
        boolean leftRight = pairing.equals("left");

        if (leftRight) {
            replica.at(0).eSet(LEFT, replica.at(3));   // p0 leaves p1 for p3
            other.at(4).eSet(LEFT, other.at(3));       // and p4 takes p3 first
        } else {
            replica.at(1).eSet(MENTOR, replica.at(0)); // p1 leaves p2 for p0
            other.at(1).eSet(MENTOR, other.at(3));     // and for p3, on the other side
        }
        commit(other);
        HeadlessMergePolicy policy = winner.equals("local") ? new PreferLocalPolicy() : new PreferIncomingPolicy();
        assertEquals(UpdateResult.Status.MERGED, replica.suspended(() -> replica.controller.update(policy)).status());
        CommitResult.Status committed = replica.controller.commit(LOG).status();
        assertTrue(committed == CommitResult.Status.COMMITTED || committed == CommitResult.Status.NOTHING_TO_COMMIT,
                "the replica's commit after the merge: " + committed);

        Project head = agreeing(service, replica, reader);
        if (leftRight) {
            assertPairsWhole(head, "left", "right");
            assertEquals(winner.equals("local") ? List.of("p3") : List.of("p1"), references(head, "p0", "left"));
            assertEquals(winner.equals("local") ? List.of() : List.of("p3"), references(head, "p4", "left"));
        } else {
            assertPairsWhole(head, "mentor", "mentees");
            assertEquals(winner.equals("local") ? List.of("p0") : List.of("p3"), references(head, "p1", "mentor"));
        }
    }

    /** Every {@code one} end names an element whose {@code other} end names it back, and the converse. */
    private static void assertPairsWhole(Project project, String one, String other) {
        for (int i = 0; i < 5; i++) {
            String x = "p" + i;
            for (String y : references(project, x, one)) {
                assertTrue(references(project, y, other).contains(x),
                        x + "." + one + " = " + y + " but " + y + "." + other + " = " + references(project, y, other));
            }
            for (String y : references(project, x, other)) {
                assertTrue(references(project, y, one).contains(x),
                        x + "." + other + " holds " + y + " but " + y + "." + one + " = " + references(project, y, one));
            }
        }
    }

    @ParameterizedTest(name = "from the {0} end")
    @ValueSource(strings = {"left", "right"})
    void aMergeKeepsAllThreeEndsOfASingleWithSingleTake(String end) {
        RepositoryService service = shared();
        LiveUser replica = new LiveUser(service);
        LiveUser other = new LiveUser(service);
        LiveUser reader = new LiveUser(service);

        if (end.equals("left")) {
            replica.at(2).eSet(LEFT, replica.at(1));   // takes p1 from p0: p0.left cleared, p1.right moved, p2.left set
        } else {
            replica.at(1).eSet(RIGHT, replica.at(2));  // the same take written from p1's end
        }
        other.at(4).eSet(NAME, "renamed");
        commit(other);
        sync(replica);

        Project head = agreeing(service, replica, reader);
        assertEquals(List.of("p1"), references(head, "p2", "left"), "p2's left at head");
        assertEquals(List.of("p2"), references(head, "p1", "right"), "p1's right at head");
        assertEquals(List.of(), references(head, "p0", "left"), "p0's left at head");
    }

    @Test
    void aSingleWithSingleSetToTheValueAlreadyHeldChangesNothing() {
        RepositoryService service = shared();
        LiveUser replica = new LiveUser(service);
        LiveUser other = new LiveUser(service);
        LiveUser reader = new LiveUser(service);

        replica.at(3).eSet(LEFT, replica.at(2));       // p2 had no right
        other.at(2).eSet(NAME, "renamed");
        commit(other);
        sync(replica);

        Project head = agreeing(service, replica, reader);
        assertEquals(List.of("p2"), references(head, "p3", "left"), "p3's left at head");
        assertEquals(List.of("p3"), references(head, "p2", "right"), "p2's right at head");
    }

    @ParameterizedTest(name = "with a policy: {0}")
    @ValueSource(booleans = {false, true})
    void aSingleWithSingleSetAndItsReversalDoNotOutliveAnUpdate(boolean withPolicy) {
        RepositoryService service = shared();
        LiveUser replica = new LiveUser(service);
        LiveUser other = new LiveUser(service);
        LiveUser reader = new LiveUser(service);

        replica.at(0).eSet(LEFT, replica.at(3));       // p0 leaves p1 for p3
        replica.at(0).eSet(LEFT, replica.at(1));       // and goes back
        other.at(4).eSet(LEFT, other.at(3));           // meanwhile p3 becomes p4's: a leftover pair would undo that
        commit(other);
        UpdateResult update = replica.suspended(() -> withPolicy
                ? replica.controller.update(new PreferLocalPolicy())
                : replica.controller.update());
        assertEquals(UpdateResult.Status.UPDATED, update.status());

        assertEquals(List.of(), replica.space.pendingOperations(), "pending after the update");
        Project head = agreeing(service, replica, reader);
        assertEquals(List.of("p4"), references(head, "p3", "right"), "p3's right at head");
        assertEquals(List.of("p0"), references(head, "p1", "right"), "p1's right at head");
    }

    @ParameterizedTest(name = "from the {0} end")
    @ValueSource(strings = {"likes", "likedBy"})
    void aMergeKeepsBothEndsOfAManyToManyInsert(String end) {
        RepositoryService service = shared();
        LiveUser replica = new LiveUser(service);
        LiveUser other = new LiveUser(service);
        LiveUser reader = new LiveUser(service);

        if (end.equals("likes")) {
            replica.list(0, LIKES).add(0, replica.at(1));      // p0 likes p1 first: two operations, one per end
        } else {
            replica.list(2, LIKED_BY).add(0, replica.at(1));   // the same pairing written from the other end
        }
        other.at(4).eSet(NAME, "renamed");
        commit(other);
        sync(replica);

        Project head = agreeing(service, replica, reader);
        if (end.equals("likes")) {
            assertEquals(List.of("p1", "p2", "p3"), references(head, "p0", "likes"), "p0's likes at head");
            assertEquals(List.of("p0"), references(head, "p1", "likedBy"), "p1's likedBy at head");
        } else {
            assertEquals(List.of("p1", "p0", "p4"), references(head, "p2", "likedBy"), "p2's likedBy at head");
            assertEquals(List.of("p2"), references(head, "p1", "likes"), "p1's likes at head");
        }
    }

    @Test
    void aMergedReorderOfOneEndLeavesTheOtherAlone() {
        RepositoryService service = shared();
        LiveUser replica = new LiveUser(service);
        LiveUser other = new LiveUser(service);
        LiveUser reader = new LiveUser(service);

        replica.list(0, LIKES).move(1, 0);                     // p2, p3 to p3, p2: p2's likedBy must stay p0, p4
        other.at(4).eSet(NAME, "renamed");
        commit(other);
        sync(replica);

        Project head = agreeing(service, replica, reader);
        assertEquals(List.of("p3", "p2"), references(head, "p0", "likes"), "p0's likes at head");
        assertEquals(List.of("p0", "p4"), references(head, "p2", "likedBy"), "p2's likedBy at head");
    }

    @ParameterizedTest(name = "with a policy: {0}")
    @ValueSource(booleans = {false, true})
    void aManyToManyAddAndItsRemoveDoNotOutliveAnUpdate(boolean withPolicy) {
        RepositoryService service = shared();
        LiveUser replica = new LiveUser(service);
        LiveUser other = new LiveUser(service);
        LiveUser reader = new LiveUser(service);

        replica.list(0, LIKES).add(0, replica.at(1));
        replica.list(1, LIKED_BY).remove(replica.at(0));        // taken back from the other end
        other.list(0, LIKES).add(0, other.at(4));               // p4, p2, p3
        commit(other);
        UpdateResult update = replica.suspended(() -> withPolicy
                ? replica.controller.update(new PreferLocalPolicy())
                : replica.controller.update());
        assertEquals(UpdateResult.Status.UPDATED, update.status());

        assertEquals(List.of(), replica.space.pendingOperations(), "pending after the update");
        Project head = agreeing(service, replica, reader);
        assertEquals(List.of("p4", "p2", "p3"), references(head, "p0", "likes"), "p0's likes at head");
        assertEquals(List.of("p0"), references(head, "p4", "likedBy"), "p4's likedBy at head");
    }

    @ParameterizedTest(name = "with a policy: {0}")
    @ValueSource(booleans = {false, true})
    void aBatchThatNetsToNothingDoesNotOutliveAnUpdate(boolean withPolicy) {
        RepositoryService service = shared();
        LiveUser replica = new LiveUser(service);
        LiveUser other = new LiveUser(service);
        LiveUser reader = new LiveUser(service);

        FeatureMap mixed = replica.mixed();
        mixed.move(0, 1);                                // b, a, c
        mixed.move(1, 0);                                // a, b, c: where it started
        other.mixed().add(0, NOTE, "x");                 // x, a, b, c
        commit(other);
        UpdateResult update = replica.suspended(() -> withPolicy
                ? replica.controller.update(new PreferLocalPolicy())
                : replica.controller.update());
        assertEquals(UpdateResult.Status.UPDATED, update.status());

        assertEquals(List.of(), replica.space.pendingOperations(), "pending after the update");
        Project head = agreeing(service, replica, reader);
        assertEquals(List.of("x", "a", "b", "c"), replica.mixed().stream().map(e -> (String) e.getValue()).toList());
        assertEquals(CommitResult.Status.NOTHING_TO_COMMIT, replica.controller.commit(LOG).status());
        assertSame(head, service.checkout(PROJECT).project(), "head after the replica's empty commit");
    }

    /**
     * Head, the replica, a third user who takes the update, and head plus whatever the replica holds pending: all one
     * model. The last is what a reopen replays and a commit sends, so a pending batch that disagrees with the replica's
     * own model shows here without either.
     */
    private static Project agreeing(RepositoryService service, LiveUser replica, LiveUser reader) {
        Project head = service.checkout(PROJECT).project();
        assertSame(head, replica.space.project(), "the replica against head");
        Project replayed = head.copy();
        for (AbstractOperation op : replica.space.pendingOperations()) {
            op.apply(replayed);
        }
        assertSame(replica.space.project(), replayed, "head plus the replica's pending operations");
        assertEquals(UpdateResult.Status.UPDATED, reader.suspended(reader.controller::update).status());
        assertSame(head, reader.space.project(), "a third live user against head");
        return head;
    }

    private static void commit(LiveUser user) {
        assertEquals(CommitResult.Status.COMMITTED, user.controller.commit(LOG).status());
    }

    /** The replica's commit, refused once because the other user's is in the way, then merged and retried. */
    private static void sync(LiveUser replica) {
        assertEquals(CommitResult.Status.REJECTED, replica.controller.commit(LOG).status(),
                "the replica's first commit, behind the other user's");
        replica.suspended(() -> replica.controller.update(new PreferLocalPolicy()));
        commit(replica);
    }

    /** A reference's targets by id, single or many: a single reference reads as a list of none or one. */
    private static List<String> references(Project project, String owner, String feature) {
        return project.element(ModelElementId.fromString(owner)).references(feature).stream()
                .map(ModelElementId::value).toList();
    }

    private static void assertSame(Project expected, Project actual, String what) {
        Project copy = actual.copy();
        assertTrue(expected.copy().equals(copy), what + " differs:\n  "
                + String.join("\n  ", ProjectDigest.differences(expected, copy, 6)));
    }

    private static RepositoryService shared() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share(PROJECT, seed(), LOG);
        return service;
    }

    /** A workbench-like user: a live structured project recorded by notification. */
    private static final class LiveUser {
        final ProjectSpace space;
        final XMIResource club;
        final NotificationChangeRecorder recorder;
        final SynchronizationController controller;

        LiveUser(RepositoryService service) {
            CheckoutResult checkout = service.checkout(PROJECT);
            StructuredEmfProject project = StructuredEmfProject.of(checkout.project(), List.of(PKG));
            space = new ProjectSpace(PROJECT, project, checkout.version());
            club = project.resourceFor(PKG);
            recorder = new NotificationChangeRecorder(club);
            recorder.install(() -> space);
            controller = new SynchronizationController(service, space);
        }

        EObject at(int i) {
            return club.getEObject("p" + i);
        }

        @SuppressWarnings("unchecked")
        EList<EObject> list(int i, EReference many) {
            return (EList<EObject>) at(i).eGet(many);
        }

        FeatureMap mixed() {
            return (FeatureMap) club.getEObject("club").eGet(MIXED);
        }

        <T> T suspended(Supplier<T> sync) {
            recorder.suspend();
            try {
                return sync.get();
            } finally {
                recorder.resume();
            }
        }
    }

    /**
     * A club of five: {@code p2} mentors {@code p1}, {@code p3} mentors {@code p4}, and the club's feature map holds
     * the notes {@code a}, {@code b}, {@code c}. {@code p0} likes {@code p2} then {@code p3}, and {@code p4} likes
     * {@code p2}, so {@code p2} is liked by {@code p0} then {@code p4}. {@code p0}'s left is {@code p1}, so {@code p1}'s
     * right is {@code p0}.
     */
    @SuppressWarnings("unchecked")
    private static Project seed() {
        EmfModelMapper mapper = new EmfModelMapper();
        XMIResource resource = (XMIResource) mapper.newResourceSet(PKG).createResource(URI.createURI("seed.xmi"));
        EObject club = EcoreUtil.create(CLUB);
        resource.setID(club, "club");
        resource.getContents().add(club);
        for (int i = 0; i < 5; i++) {
            EObject person = EcoreUtil.create(PERSON);
            resource.setID(person, "p" + i);
            person.eSet(NAME, "person " + i);
            ((EList<EObject>) club.eGet(MEMBERS)).add(person);
        }
        ((EObject) resource.getEObject("p1")).eSet(MENTOR, resource.getEObject("p2"));
        ((EObject) resource.getEObject("p4")).eSet(MENTOR, resource.getEObject("p3"));
        resource.getEObject("p0").eSet(LEFT, resource.getEObject("p1"));
        EList<EObject> likes = (EList<EObject>) resource.getEObject("p0").eGet(LIKES);
        likes.add(resource.getEObject("p2"));
        likes.add(resource.getEObject("p3"));
        ((EList<EObject>) resource.getEObject("p4").eGet(LIKES)).add(resource.getEObject("p2"));
        FeatureMap mixed = (FeatureMap) club.eGet(MIXED);
        for (String note : List.of("a", "b", "c")) {
            mixed.add(NOTE, note);
        }
        return mapper.toStructuredProject(resource, "Club", PKG.getNsURI());
    }
}
