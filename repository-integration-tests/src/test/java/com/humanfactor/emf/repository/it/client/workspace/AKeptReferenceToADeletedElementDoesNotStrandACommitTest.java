package com.humanfactor.emf.repository.it.client.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;
import com.humanfactor.emf.repository.operation.MapOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;

import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.EMap;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * <b>A local reference to an element the other user deleted, kept by the merge, does not strand the commit that
 * carries it</b> — on a live EMF model as on the neutral one.
 *
 * <h2>The shape</h2>
 * One user creates an item and commits. The other deletes it and commits. The first, not yet updated, adds a reference
 * to it — a list entry, a single reference, a map entry whose value is the item, or a feature-map citation — and
 * commits. That is refused as stale; the user updates, keeping the local side, and commits again.
 *
 * <h2>What went wrong, and only on a live model</h2>
 * A delete is authoritative over references to the element, so the merge removes any reference left naming it. It
 * found them by scanning the merged workspace, which works on the neutral model: re-applying the local add there
 * leaves a dangling entry, the scan finds it, and the merge appends the removal, so the package nets to nothing. A live
 * model cannot hold a reference to an object that does not exist, so re-applying the add did nothing, the scan found
 * nothing, and the merged pending kept an add naming a deleted element. The server refused the next commit with
 * <i>reference to unknown element</i> — and every commit after it, since the add stayed pending, taking the user's
 * other edits with it. Found by {@link ALiveJournaledReplicaReopensAsItWasTest}, through a feature-map citation.
 *
 * <h2>What is asserted</h2>
 * The re-commit lands or has nothing to send, nothing is left pending, and the user's model is head's model by value.
 * Each kind of reference runs on a live model and on the neutral one, and the user's other edit, made in the same
 * batch, must reach the server: a stranded commit loses exactly that.
 */
class AKeptReferenceToADeletedElementDoesNotStrandACommitTest {

    private static final LogMessage LOG = new LogMessage("test", Instant.EPOCH, "edit");
    private static final String PROJECT = "kept-reference";
    private static final ModelElementId LIB = ModelElementId.fromString("lib");
    private static final ModelElementId KEEPER = ModelElementId.fromString("keeper");
    private static final ModelElementId DOOMED = ModelElementId.fromString("doomed");
    /** An item the stale user gives an edge to the doomed one and then deletes, in the same batch. */
    private static final ModelElementId SPARE = ModelElementId.fromString("spare");

    private static final EPackage PKG;
    private static final EClass LIBRARY;
    private static final EClass ITEM;
    private static final EAttribute TITLE;
    private static final EReference ITEMS;
    private static final EReference REFS;
    private static final EReference FAVOURITE;
    private static final EReference LINKS;
    private static final EAttribute MIXED;
    private static final EReference CITE;

    static {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        PKG = f.createEPackage();
        PKG.setName("kr");
        PKG.setNsURI("http://example.org/kept-reference");
        PKG.setNsPrefix("kr");
        ITEM = f.createEClass();
        ITEM.setName("Item");
        LIBRARY = f.createEClass();
        LIBRARY.setName("Library");
        PKG.getEClassifiers().addAll(List.of(ITEM, LIBRARY));
        TITLE = f.createEAttribute();
        TITLE.setName("title");
        TITLE.setEType(EcorePackage.Literals.ESTRING);
        REFS = reference(f, "refs", ITEM, -1, false);
        FAVOURITE = reference(f, "favourite", ITEM, 1, false);
        // A String -> Item map whose value is a cross reference, so an entry is an edge to the item.
        EClass link = f.createEClass();
        link.setName("StringToItem");
        link.setInstanceClassName("java.util.Map$Entry");
        EAttribute key = f.createEAttribute();
        key.setName("key");
        key.setEType(EcorePackage.Literals.ESTRING);
        link.getEStructuralFeatures().add(key);
        link.getEStructuralFeatures().add(reference(f, "value", ITEM, 1, false));
        PKG.getEClassifiers().add(link);
        LINKS = reference(f, "links", link, -1, true);
        ITEM.getEStructuralFeatures().addAll(List.of(TITLE, REFS, FAVOURITE, LINKS));
        ITEMS = reference(f, "items", ITEM, -1, true);
        MIXED = f.createEAttribute();
        MIXED.setName("mixed");
        MIXED.setEType(EcorePackage.Literals.EFEATURE_MAP_ENTRY);
        MIXED.setUpperBound(-1);
        annotate(MIXED, "kind", "group");
        CITE = reference(f, "cite", ITEM, -1, false);
        CITE.setVolatile(true);
        CITE.setTransient(true);
        CITE.setDerived(true);
        annotate(CITE, "group", "#mixed");
        LIBRARY.getEStructuralFeatures().addAll(List.of(ITEMS, MIXED, CITE));
    }

    private static EReference reference(EcoreFactory f, String name, EClass type, int upper, boolean containment) {
        EReference r = f.createEReference();
        r.setName(name);
        r.setEType(type);
        r.setUpperBound(upper);
        r.setContainment(containment);
        return r;
    }

    private static void annotate(EStructuralFeature feature, String key, String value) {
        EAnnotation a = EcoreFactory.eINSTANCE.createEAnnotation();
        a.setSource(ExtendedMetaData.ANNOTATION_URI);
        a.getDetails().put(key, value);
        feature.getEAnnotations().add(a);
    }

    /** The kinds of edge a user can add to an element: one per structure the merge's dangling scrub walks. */
    enum Edge {
        LIST_ENTRY, SINGLE_REFERENCE, MAP_VALUE, FEATURE_MAP_CITATION
    }

    /** How the stale user's model is held: as the workbench holds it, or as the neutral client does. */
    enum Model {
        LIVE, NEUTRAL
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Edge.class)
    void onALiveModel(Edge edge) {
        run(edge, Model.LIVE);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Edge.class)
    void onTheNeutralModel(Edge edge) {
        run(edge, Model.NEUTRAL);
    }

    /**
     * The edge's owner is deleted later in the same batch. Nothing dangles at the end, so a scan of the merged
     * workspace finds nothing to remove and nothing pairs with the add; the server checks each operation as it replays,
     * reaches the add, and refuses it. A live model never kept the add, having nothing to point at; the neutral model
     * did, and so did a merge on a neutral overlay over a live model, which is how it was found (design note
     * {@code metamodel-aware-merging.md}, step 2). Only edges an item owns: the feature-map citation is the library's.
     */
    @ParameterizedTest(name = "{0}")
    @EnumSource(value = Edge.class, names = {"LIST_ENTRY", "SINGLE_REFERENCE", "MAP_VALUE"})
    void whenTheSameBatchDeletesTheEdgesOwner(Edge edge) {
        // RETRY-POLICY: not a retry loop. It runs the scenario once per model kind, each on its own server, and the
        // one refused commit inside it is the stale refusal the scenario asserts, answered by a single update.
        for (Model model : Model.values()) {
            RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
            service.share(PROJECT, seed(), LOG);
            User stale = new User(service, model);
            User deleter = new User(service, model);
            deleter.deleteDoomed();
            assertEquals(CommitResult.Status.COMMITTED, deleter.controller.commit(LOG).status());

            stale.retitleKeeper("mine");
            stale.addEdgeToDoomed(edge, SPARE);
            stale.deleteItem(SPARE);
            assertEquals(CommitResult.Status.REJECTED, stale.controller.commit(LOG).status(), "refused as stale");
            stale.suspended(() -> stale.controller.update(new PreferLocalPolicy()));
            CommitResult again = stale.controller.commit(LOG);
            assertTrue(again.status() == CommitResult.Status.COMMITTED, model + ": re-commit " + again.status());
            assertEquals(List.of(), stale.space.pendingOperations(), model + ": nothing left pending");
            Project head = service.checkout(PROJECT).project();
            assertEquals("mine", head.element(KEEPER).getAttribute("title"), model + ": the other edit landed");
            assertFalse(head.contains(SPARE), model + ": the spare item's delete landed");
        }
    }

    private void run(Edge edge, Model model) {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share(PROJECT, seed(), LOG);
        User stale = new User(service, model);
        User deleter = new User(service, model);

        // The stale user's peer deletes an item both started with, and commits.
        deleter.deleteDoomed();
        assertEquals(CommitResult.Status.COMMITTED, deleter.controller.commit(LOG).status());

        // Not yet updated, the stale user retitles another item and adds an edge to the deleted one, in one batch.
        stale.retitleKeeper("mine");
        stale.addEdgeToDoomed(edge);
        assertEquals(CommitResult.Status.REJECTED, stale.controller.commit(LOG).status(), "refused as stale");
        UpdateResult merged = stale.suspended(() -> stale.controller.update(new PreferLocalPolicy()));
        assertNotEquals(UpdateResult.Status.UP_TO_DATE, merged.status(), "the update brought the delete in");

        CommitResult again = stale.controller.commit(LOG); // threw "reference to unknown element" on a live model
        assertTrue(again.status() == CommitResult.Status.COMMITTED
                || again.status() == CommitResult.Status.NOTHING_TO_COMMIT, "re-commit: " + again.status());
        assertEquals(List.of(), stale.space.pendingOperations(), "nothing is left pending to strand the next commit");

        Project head = service.checkout(PROJECT).project();
        assertEquals("mine", head.element(KEEPER).getAttribute("title"), "the batch's other edit reached the server");
        Project mine = stale.space.project().copy();
        assertTrue(head.equals(mine), "the user's model is not head's:\n  "
                + String.join("\n  ", ProjectDigest.differences(head, mine, 6)));
    }

    /** One user: a space over a live or neutral model, a recorder on the live one, a controller. */
    private static final class User {
        final ProjectSpace space;
        final SynchronizationController controller;
        final XMIResource library; // null for the neutral model
        final NotificationChangeRecorder recorder;

        User(RepositoryService service, Model model) {
            CheckoutResult checkout = service.checkout(PROJECT);
            Project project = model == Model.LIVE
                    ? StructuredEmfProject.of(checkout.project(), List.of(PKG)) : checkout.project();
            space = new ProjectSpace(PROJECT, project, checkout.version());
            controller = new SynchronizationController(service, space);
            if (model == Model.LIVE) {
                library = ((StructuredEmfProject) project).resourceFor(PKG);
                recorder = new NotificationChangeRecorder(library);
                recorder.install(() -> space);
            } else {
                library = null;
                recorder = null;
            }
        }

        <T> T suspended(Supplier<T> sync) {
            if (recorder == null) {
                return sync.get();
            }
            recorder.suspend();
            try {
                return sync.get();
            } finally {
                recorder.resume();
            }
        }

        void deleteDoomed() {
            deleteItem(DOOMED);
        }

        void deleteItem(ModelElementId item) {
            if (library != null) {
                EcoreUtil.delete(library.getEObject(item.toString()), true);
                return;
            }
            Project p = space.project();
            apply(new MultiReferenceOperation(LIB, "items", false, p.element(LIB).references("items").indexOf(item),
                    List.of(item)));
            apply(new CreateDeleteOperation(List.of(p.element(item).deepCopy()), true));
        }

        void retitleKeeper(String title) {
            if (library != null) {
                library.getEObject(KEEPER.toString()).eSet(TITLE, title);
                return;
            }
            Object was = space.project().element(KEEPER).getAttribute("title");
            apply(new com.humanfactor.emf.repository.operation.AttributeOperation(KEEPER, "title", was, title));
        }

        @SuppressWarnings("unchecked")
        void addEdgeToDoomed(Edge edge) {
            addEdgeToDoomed(edge, KEEPER);
        }

        @SuppressWarnings("unchecked")
        void addEdgeToDoomed(Edge edge, ModelElementId owner) {
            if (library != null) {
                EObject keeper = library.getEObject(owner.toString());
                EObject doomed = library.getEObject(DOOMED.toString());
                switch (edge) {
                    case LIST_ENTRY -> ((EList<EObject>) keeper.eGet(REFS)).add(doomed);
                    case SINGLE_REFERENCE -> keeper.eSet(FAVOURITE, doomed);
                    case MAP_VALUE -> ((EMap<String, EObject>) keeper.eGet(LINKS)).put("best", doomed);
                    case FEATURE_MAP_CITATION -> ((FeatureMap) library.getEObject(LIB.toString()).eGet(MIXED))
                            .add(CITE, doomed);
                }
                return;
            }
            ModelElement keeper = space.project().element(owner);
            switch (edge) {
                case LIST_ENTRY -> apply(new MultiReferenceOperation(owner, "refs", true,
                        keeper.references("refs").size(), List.of(DOOMED)));
                case SINGLE_REFERENCE -> apply(new SingleReferenceOperation(owner, "favourite", null, DOOMED));
                case MAP_VALUE -> apply(new MapOperation(owner, "links", "best", null, MapValue.ref(DOOMED)));
                case FEATURE_MAP_CITATION -> apply(new FeatureMapOperation(LIB, "mixed", true,
                        space.project().element(LIB).featureMap("mixed").size(), FeatureMapEntry.ref("cite", DOOMED)));
            }
        }

        private void apply(AbstractOperation op) {
            op.apply(space.project());
            space.record(op);
        }
    }

    /** A library holding the item that survives and the one that is deleted. */
    @SuppressWarnings("unchecked")
    private static Project seed() {
        EmfModelMapper mapper = new EmfModelMapper();
        XMIResource resource = (XMIResource) mapper.newResourceSet(PKG).createResource(URI.createURI("seed.xmi"));
        EObject lib = EcoreUtil.create(LIBRARY);
        resource.setID(lib, LIB.toString());
        resource.getContents().add(lib);
        for (ModelElementId id : List.of(KEEPER, DOOMED, SPARE)) {
            EObject item = EcoreUtil.create(ITEM);
            resource.setID(item, id.toString());
            item.eSet(TITLE, id.toString());
            ((EList<EObject>) lib.eGet(ITEMS)).add(item);
        }
        return mapper.toStructuredProject(resource, "Library", PKG.getNsURI());
    }
}
