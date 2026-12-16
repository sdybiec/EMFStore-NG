package com.humanfactor.emf.repository.it.client.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.api.ValidationException;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.clientkit.emf.EmfMetamodels;
import com.humanfactor.emf.repository.emf.EcoreConformance;
import com.humanfactor.emf.repository.it.integrity.WellFormedness;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.merge.RecordedOperations;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.validation.ConformancePolicy;
import java.time.Instant;
import java.util.List;
import org.eclipse.emf.ecore.EAnnotation;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.ExtendedMetaData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * The three items of step 4 of {@code docs/design/metamodel-aware-merging.md}, each as an outcome that is wrong today
 * for a client that edits the plain model — the browser, the command line — and that the schema the server already
 * holds would let it get right. Written before step 4, so that each item earns its work by a failure, as ADR 0021 asks
 * of a schema field and as step 3 learned the hard way (design ledger, 2026-12-10).
 *
 * <p>The server is at its strictest: the metamodel uploaded, every writer's commit refused on a violation. Edits are
 * recorded the way the browser engine's {@code recordAll} records them ({@link RecordedOperations}); merges run on the
 * plain model, as the browser's and the command line's do.
 *
 * <p>Gated on {@code vellum.knownGaps}: they fail until step 4 is built, and a red test in the ordinary build would hide
 * every other result. Run them with {@code -Dvellum.knownGaps=true}.
 */
@EnabledIfSystemProperty(named = "vellum.knownGaps", matches = "true")
class PlainModelClientsNeedTheSchemaTest {

    private static final String PROJECT = "plain";
    private static final LogMessage LOG = new LogMessage("test", Instant.EPOCH, "edit");
    private static final EPackage PKG;
    private static final ModelElementId LIB = ModelElementId.fromString("lib");
    private static final ModelElementId I0 = ModelElementId.fromString("i0");
    private static final ModelElementId I1 = ModelElementId.fromString("i1");
    private static final ModelElementId I2 = ModelElementId.fromString("i2");

    static {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        PKG = f.createEPackage();
        PKG.setName("plain");
        PKG.setNsURI("http://example.org/plain-clients");
        PKG.setNsPrefix("plain");
        EClass item = f.createEClass();
        item.setName("Item");
        EClass library = f.createEClass();
        library.setName("Library");
        PKG.getEClassifiers().addAll(List.of(item, library));

        EReference children = many(f.createEReference(), "children", item, true);
        EReference mentor = f.createEReference();
        mentor.setName("mentor");
        mentor.setEType(item);
        EReference mentees = many(f.createEReference(), "mentees", item, false);
        mentor.setEOpposite(mentees);
        mentees.setEOpposite(mentor);
        item.getEStructuralFeatures().addAll(List.of(children, mentor, mentees));

        EReference items = many(f.createEReference(), "items", item, true);
        EAttribute mixed = f.createEAttribute();
        mixed.setName("mixed");
        mixed.setEType(EcorePackage.Literals.EFEATURE_MAP_ENTRY);
        mixed.setUpperBound(-1);
        annotate(mixed, "kind", "group");
        EReference held = many(f.createEReference(), "held", item, false); // unique, as an EReference is by default
        held.setVolatile(true);
        held.setTransient(true);
        held.setDerived(true);
        annotate(held, "group", "#mixed");
        library.getEStructuralFeatures().addAll(List.of(items, mixed, held));
    }

    /**
     * Item 1: two users each move one item under the other. This client's merge is not given the schema, so it cannot
     * tell which features contain and keeps both moves. Until 2026-12-16 the server accepted the loop and only reported
     * it; it now refuses the commit, so this client's sync cannot land, which this case still reports as a failure. The
     * browser's merge is given the schema and drops the move ({@code Merger#withContainment}); the workbench's live
     * model refuses it too. What is left is this Java plain-model client fetching the schema as the browser does.
     */
    @Test
    void aMergeOnThePlainModelNeverCommitsAContainmentLoop() {
        RepositoryService server = governed();
        Client a = new Client(server);
        Client b = new Client(server);
        a.record(new ReparentOperation(I1, LIB, "items", 1, I2, "children", 0));
        b.record(new ReparentOperation(I2, LIB, "items", 2, I1, "children", 0));
        a.sync();
        b.sync();

        assertEquals(List.of(), WellFormedness.check(server.checkout(PROJECT).project(), WellFormedness.of(PKG)),
                "head breaks its metamodel after two plain-model merges");
    }

    /**
     * Item 2: two users each put the same item into a feature-map member the metamodel declares unique, writing the
     * operation as an app does — without the {@code unique} mark, which a feature-map add defaults to off. The merge
     * then keeps both adds; the strict server refuses the second user's commit for the repeat, and that user's sync can
     * never land. With the mark written by hand the merge absorbs the second add and the test passes, so this one is
     * the recorder marking it from the schema.
     */
    @Test
    void anAddToAUniqueFeatureMapMemberWrittenWithoutTheMarkStillLandsOnce() {
        RepositoryService server = governed();
        Client a = new Client(server);
        Client b = new Client(server);
        a.record(new FeatureMapOperation(LIB, "mixed", true, 0, FeatureMapEntry.ref("held", I0)));
        b.record(new FeatureMapOperation(LIB, "mixed", true, 0, FeatureMapEntry.ref("held", I0)));
        a.sync();
        b.sync();

        Project head = server.checkout(PROJECT).project();
        assertEquals(1, head.element(LIB).featureMap("mixed").size(), "the item is held once");
        assertEquals(List.of(), WellFormedness.check(head, WellFormedness.of(PKG)));
    }

    /**
     * Item 3: a user sets one end of a two-way reference, writing the operation as an app does. On the plain model that
     * writes only {@code i0.mentor}; {@code i1.mentees} never hears of it, and the strict server refuses half a pair.
     *
     * <p><b>Naming the other end on the operation is not enough</b>, which was checked by hand-writing it with
     * {@code bidirectional} and {@code mentees} set: the plain model writes only the end an operation names. A live EMF
     * model writes both, and its recorder records both. So a schema-aware recorder for plain-model clients has to
     * write the other end as well — and release a previous partner's end, as EMF's inverse handling does — which is
     * more than marking the operation (design ledger, 2026-12-11).
     */
    @Test
    void oneEndOfATwoWayReferenceWrittenByAnAppLandsAsAWholePair() {
        RepositoryService server = governed();
        Client a = new Client(server);
        a.record(new SingleReferenceOperation(I0, "mentor", null, I1));
        a.sync();

        Project head = server.checkout(PROJECT).project();
        assertEquals(List.of(I1), head.element(I0).references("mentor"));
        assertEquals(List.of(I0), head.element(I1).references("mentees"), "the other end is written too");
    }

    /** A plain-model client: a checkout, edits recorded as the browser records them, and a commit-first sync. */
    private static final class Client {
        private final RepositoryService server;
        private final ProjectSpace space;

        Client(RepositoryService server) {
            this.server = server;
            CheckoutResult co = server.checkout(PROJECT);
            this.space = new ProjectSpace(PROJECT, co.project(), co.version());
        }

        void record(AbstractOperation op) {
            AbstractOperation recorded = RecordedOperations.correctedAndApplied(op, space.project());
            if (recorded != null) {
                space.record(recorded);
            }
        }

        /**
     * Commit; on a stale base, update under prefer-local and commit again, which may find nothing left to commit when
     * the merge found head already held the edit. Anything else fails the test.
     */
        void sync() {
            SynchronizationController controller = new SynchronizationController(server, space);
            CommitResult result;
            try {
                result = controller.commit(LOG);
                if (result.status() == CommitResult.Status.REJECTED
                        && result.rejectionReason() == CommitRejectedException.Reason.STALE_BASE) {
                    controller.update(new PreferLocalPolicy());
                    result = controller.commit(LOG);
                    if (result.status() == CommitResult.Status.NOTHING_TO_COMMIT) {
                        return; // the merge absorbed the edit: head already had it, which is landing
                    }
                }
            } catch (ValidationException refused) {
                throw new AssertionError("the strict server refused this client's sync, which can never land: "
                        + refused.getMessage(), refused);
            }
            CommitResult landed = result;
            assertEquals(CommitResult.Status.COMMITTED, landed.status(),
                    () -> "the sync did not land: " + landed.rejectionReason() + " " + landed.violations());
            assertTrue(!space.hasPendingOperations(), "nothing left pending after the sync");
        }
    }

    private static RepositoryService governed() {
        RepositoryService server = new RepositoryService(new InMemoryPersistenceProvider())
                .withConformanceFactory(new EcoreConformance())
                .withConformancePolicy(ConformancePolicy.REJECT_EVERY_WRITER);
        server.share(PROJECT, seed(), LOG, PKG.getNsURI());
        server.uploadMetamodel(PROJECT, EmfMetamodels.toEcoreBundle(PKG));
        return server;
    }

    /** A library holding three items, nothing else set. */
    private static Project seed() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(LIB, "Library"));
        for (ModelElementId id : List.of(I0, I1, I2)) {
            p.addElement(ModelElement.create(id, "Item"));
            p.element(LIB).references("items").add(id);
        }
        return p;
    }

    private static EReference many(EReference r, String name, EClass type, boolean containment) {
        r.setName(name);
        r.setEType(type);
        r.setContainment(containment);
        r.setUpperBound(-1);
        return r;
    }

    private static void annotate(EStructuralFeature feature, String key, String value) {
        EAnnotation a = EcoreFactory.eINSTANCE.createEAnnotation();
        a.setSource(ExtendedMetaData.ANNOTATION_URI);
        a.getDetails().put(key, value);
        feature.getEAnnotations().add(a);
    }
}
