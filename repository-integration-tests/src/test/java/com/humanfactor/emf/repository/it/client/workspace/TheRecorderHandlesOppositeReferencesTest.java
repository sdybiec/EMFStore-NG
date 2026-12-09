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
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;

import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * <b>The notification recorder records a bidirectional reference so that every replica ends up with both ends</b> —
 * a single reference paired with a single, with a list, and a list paired with a list.
 *
 * <h2>Why it needs a guard of its own</h2>
 * One edit to one end of an {@code eOpposite} pair is several notifications: EMF writes the other end too, and when the
 * target was held by someone else it takes it from them first. The recorder writes each notification as its own
 * operation, flagged bidirectional. Replayed on the neutral model, each writes only its own end, so the batch must
 * carry every end that moved; applied to a live model, the first already writes both ends, so the second must find
 * nothing to do rather than fail. Either half wrong gives a replica, or head, with one end of a pair and not the other,
 * and the only tests that edited such a pair through the recorder until now were the Sonoteca regression for one
 * duplicate add and a random walk that happened to include one (design ledger, 2026-12-09).
 *
 * <h2>What is asserted</h2>
 * A scripted sequence per pairing, edited from both ends, with a target taken from one owner by another, a reorder,
 * a clear, and an insert into the many end at a position. After every edit, the batch the recorder wrote, replayed onto
 * a neutral copy of the base, must give the live model exactly; then it commits, head must equal the editor's model,
 * and a second live user who takes the update must equal head too.
 */
class TheRecorderHandlesOppositeReferencesTest {

    private static final LogMessage LOG = new LogMessage("test", Instant.EPOCH, "edit");
    private static final String PROJECT = "opposites";

    private static final EPackage PKG;
    private static final EClass CLUB;
    private static final EClass PERSON;
    private static final EAttribute NAME;
    private static final EReference MEMBERS;
    private static final EReference LEFT;
    private static final EReference RIGHT;
    private static final EReference MENTOR;
    private static final EReference MENTEES;
    private static final EReference LIKES;
    private static final EReference LIKED_BY;

    static {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        PKG = f.createEPackage();
        PKG.setName("opp");
        PKG.setNsURI("http://example.org/opposites");
        PKG.setNsPrefix("opp");
        PERSON = f.createEClass();
        PERSON.setName("Person");
        CLUB = f.createEClass();
        CLUB.setName("Club");
        PKG.getEClassifiers().addAll(List.of(PERSON, CLUB));
        NAME = f.createEAttribute();
        NAME.setName("name");
        NAME.setEType(EcorePackage.Literals.ESTRING);
        LEFT = reference(f, "left", 1);
        RIGHT = reference(f, "right", 1);
        pair(LEFT, RIGHT);
        MENTOR = reference(f, "mentor", 1);
        MENTEES = reference(f, "mentees", -1);
        pair(MENTOR, MENTEES);
        LIKES = reference(f, "likes", -1);
        LIKED_BY = reference(f, "likedBy", -1);
        pair(LIKES, LIKED_BY);
        PERSON.getEStructuralFeatures().addAll(List.of(NAME, LEFT, RIGHT, MENTOR, MENTEES, LIKES, LIKED_BY));
        MEMBERS = f.createEReference();
        MEMBERS.setName("members");
        MEMBERS.setEType(PERSON);
        MEMBERS.setUpperBound(-1);
        MEMBERS.setContainment(true);
        CLUB.getEStructuralFeatures().add(MEMBERS);
    }

    private static EReference reference(EcoreFactory f, String name, int upper) {
        EReference r = f.createEReference();
        r.setName(name);
        r.setEType(PERSON);
        r.setUpperBound(upper);
        return r;
    }

    private static void pair(EReference a, EReference b) {
        a.setEOpposite(b);
        b.setEOpposite(a);
    }

    /** A pairing of the two ends, and a scripted sequence of edits made to them from either end. */
    enum Pairing {
        SINGLE_WITH_SINGLE(List.of(
                p -> p.at(0).eSet(LEFT, p.at(1)),
                p -> p.at(2).eSet(LEFT, p.at(1)),             // takes p1 from p0: p0.left is cleared
                p -> p.at(1).eSet(RIGHT, p.at(3)),            // from the other end: p2.left cleared, p3.left set
                p -> p.at(0).eSet(RIGHT, p.at(2)),
                p -> p.at(3).eSet(LEFT, null))),
        SINGLE_WITH_MANY(List.of(
                p -> p.at(0).eSet(MENTOR, p.at(1)),
                p -> p.list(1, MENTEES).add(p.at(2)),
                p -> p.list(3, MENTEES).add(p.at(0)),         // takes p0 from p1's mentees
                p -> p.list(1, MENTEES).add(0, p.at(3)),       // an insert at a position: the set comes first
                p -> p.list(1, MENTEES).move(0, 1),           // a reorder of the many end
                p -> p.at(2).eSet(MENTOR, null),
                p -> p.list(3, MENTEES).clear())),
        MANY_WITH_MANY(List.of(
                p -> p.list(0, LIKES).add(p.at(1)),
                p -> p.list(0, LIKES).add(p.at(2)),
                p -> p.list(1, LIKED_BY).add(p.at(3)),
                p -> p.list(0, LIKES).move(1, 0),
                p -> p.list(2, LIKED_BY).remove(p.at(0)),
                p -> p.list(3, LIKES).add(p.at(2)),
                p -> p.list(0, LIKES).clear()));

        final List<Consumer<LiveUser>> edits;

        Pairing(List<Consumer<LiveUser>> edits) {
            this.edits = edits;
        }
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Pairing.class)
    void bothEndsReachEveryReplica(Pairing pairing) {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share(PROJECT, seed(), LOG);
        Project base = service.checkout(PROJECT).project();
        LiveUser editor = new LiveUser(service);
        LiveUser reader = new LiveUser(service);

        for (int i = 0; i < pairing.edits.size(); i++) {
            pairing.edits.get(i).accept(editor);
            Project replayed = base.copy();
            for (AbstractOperation op : editor.space.pendingOperations()) {
                op.apply(replayed);
            }
            assertSame(editor.space.project(), replayed, "edit " + i + ": the recorded batch replayed on the base");

            // Committed and taken by the second user after every edit, not once at the end: a later edit can put a
            // list back into the order a wrong replay left it in, which is how the first version of this test missed
            // the order a live replica gave a many-end insert.
            assertEquals(CommitResult.Status.COMMITTED, editor.controller.commit(LOG).status(), "edit " + i);
            Project head = service.checkout(PROJECT).project();
            assertSame(head, editor.space.project(), "edit " + i + ": head after the commit, against the editor");
            assertEquals(UpdateResult.Status.UPDATED, reader.suspended(reader.controller::update).status());
            assertSame(head, reader.space.project(), "edit " + i + ": the second live user, against head");
            base = head;
        }
    }

    private static void assertSame(Project expected, Project actual, String what) {
        Project copy = actual.copy();
        assertTrue(expected.copy().equals(copy), what + " differs:\n  "
                + String.join("\n  ", ProjectDigest.differences(expected, copy, 6)));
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

        <T> T suspended(Supplier<T> sync) {
            recorder.suspend();
            try {
                return sync.get();
            } finally {
                recorder.resume();
            }
        }
    }

    /** A club of four people with no references between them yet. */
    @SuppressWarnings("unchecked")
    private static Project seed() {
        EmfModelMapper mapper = new EmfModelMapper();
        XMIResource resource = (XMIResource) mapper.newResourceSet(PKG).createResource(URI.createURI("seed.xmi"));
        EObject club = EcoreUtil.create(CLUB);
        resource.setID(club, "club");
        resource.getContents().add(club);
        for (int i = 0; i < 4; i++) {
            EObject person = EcoreUtil.create(PERSON);
            resource.setID(person, "p" + i);
            person.eSet(NAME, "person " + i);
            ((EList<EObject>) club.eGet(MEMBERS)).add(person);
        }
        return mapper.toStructuredProject(resource, "Club", PKG.getNsURI());
    }
}
