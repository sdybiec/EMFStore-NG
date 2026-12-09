package com.humanfactor.emf.repository.it.client.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.WireCodec;

import java.time.Instant;
import java.util.List;
import java.util.Map;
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
import org.junit.jupiter.params.provider.EnumSource;

/**
 * <b>Two users adding the same entry to a feature map at once converge on one entry</b> — a citation of the same item,
 * or the same note — and a live client never fails an update over a duplicate.
 *
 * <h2>What went wrong</h2>
 * The merge re-applied the kept local add onto a live EMF feature map that already held the other user's identical
 * entry. Both members here are unique, as EMF features are by default, and EMF refused the second with <i>The 'no
 * duplicates' constraint is violated</i>, failing the update (design ledger, 2026-12-09). Plain references and
 * multi-valued attributes had converged by set-union for months, because their operations carry the feature's
 * uniqueness; a feature-map operation did not, and the neutral model holds a feature map as a bag, so nothing could
 * tell a duplicate that would be refused from a repeat that is legitimate. The recorder now writes the member's
 * uniqueness into the operation, and the merge set-unions a unique add.
 *
 * <h2>What is asserted</h2>
 * <ol>
 *   <li>Two live users: the merge completes, the second user has nothing left to commit, head holds the entry once,
 *       and both users' models are head's.</li>
 *   <li>A head that already holds the entry twice — added by clients that do not set the flag, which is every record
 *       written before it — reaches a live client without failing its update, and the client can still commit.</li>
 *   <li>The flag survives both wire forms, and an operation without it encodes exactly as it did before it existed.</li>
 * </ol>
 */
class TwoUsersAddingTheSameFeatureMapEntryConvergeTest {

    private static final LogMessage LOG = new LogMessage("test", Instant.EPOCH, "edit");
    private static final String PROJECT = "same-entry";
    private static final ModelElementId LIB = ModelElementId.fromString("lib");

    private static final EPackage PKG;
    private static final EClass LIBRARY;
    private static final EClass ITEM;
    private static final EAttribute TITLE;
    private static final EReference ITEMS;
    private static final EAttribute MIXED;
    private static final EAttribute NOTE;
    private static final EReference CITE;

    static {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        PKG = f.createEPackage();
        PKG.setName("same");
        PKG.setNsURI("http://example.org/same-entry");
        PKG.setNsPrefix("same");
        ITEM = f.createEClass();
        ITEM.setName("Item");
        LIBRARY = f.createEClass();
        LIBRARY.setName("Library");
        PKG.getEClassifiers().addAll(List.of(ITEM, LIBRARY));
        TITLE = f.createEAttribute();
        TITLE.setName("title");
        TITLE.setEType(EcorePackage.Literals.ESTRING);
        ITEM.getEStructuralFeatures().add(TITLE);
        ITEMS = f.createEReference();
        ITEMS.setName("items");
        ITEMS.setEType(ITEM);
        ITEMS.setUpperBound(-1);
        ITEMS.setContainment(true);
        MIXED = f.createEAttribute();
        MIXED.setName("mixed");
        MIXED.setEType(EcorePackage.Literals.EFEATURE_MAP_ENTRY);
        MIXED.setUpperBound(-1);
        annotate(MIXED, "kind", "group");
        NOTE = f.createEAttribute();
        NOTE.setName("note");
        NOTE.setEType(EcorePackage.Literals.ESTRING);
        NOTE.setUpperBound(-1);
        member(NOTE);
        CITE = f.createEReference();
        CITE.setName("cite");
        CITE.setEType(ITEM);
        CITE.setUpperBound(-1);
        member(CITE);
        LIBRARY.getEStructuralFeatures().addAll(List.of(ITEMS, MIXED, NOTE, CITE));
    }

    private static void member(EStructuralFeature feature) {
        feature.setVolatile(true);
        feature.setTransient(true);
        feature.setDerived(true);
        annotate(feature, "group", "#mixed");
    }

    private static void annotate(EStructuralFeature feature, String key, String value) {
        EAnnotation a = EcoreFactory.eINSTANCE.createEAnnotation();
        a.setSource(ExtendedMetaData.ANNOTATION_URI);
        a.getDetails().put(key, value);
        feature.getEAnnotations().add(a);
    }

    /** The two member kinds a user can add the same entry of: a datatype and a reference. */
    enum Entry {
        NOTE("note", FeatureMapEntry.datatype("note", "read this")),
        CITATION("cite", FeatureMapEntry.ref("cite", ModelElementId.fromString("i0")));

        final String member;
        final FeatureMapEntry neutral;

        Entry(String member, FeatureMapEntry neutral) {
            this.member = member;
            this.neutral = neutral;
        }
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Entry.class)
    void twoLiveUsersConvergeOnOneEntry(Entry entry) {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share(PROJECT, seed(), LOG);
        LiveUser first = new LiveUser(service);
        LiveUser second = new LiveUser(service);

        first.add(entry);
        assertEquals(CommitResult.Status.COMMITTED, first.controller.commit(LOG).status());
        second.add(entry);
        assertEquals(CommitResult.Status.REJECTED, second.controller.commit(LOG).status(), "refused as stale");
        UpdateResult merged = second.suspended(() -> second.controller.update(new PreferLocalPolicy()));
        assertEquals(UpdateResult.Status.MERGED, merged.status());
        assertEquals(List.of(), second.space.pendingOperations(), "the duplicate add is dropped, not kept");
        assertEquals(CommitResult.Status.NOTHING_TO_COMMIT, second.controller.commit(LOG).status());

        Project head = service.checkout(PROJECT).project();
        assertEquals(1, head.element(LIB).featureMap("mixed").stream().filter(entry.neutral::equals).count(),
                "head holds the entry once");
        for (LiveUser user : List.of(first, second)) {
            user.suspended(user.controller::update);
            Project mine = user.space.project().copy();
            assertTrue(head.equals(mine), "a user's model is not head's:\n  "
                    + String.join("\n  ", ProjectDigest.differences(head, mine, 6)));
        }
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Entry.class)
    void aHeadHoldingTheEntryTwiceDoesNotFailALiveUpdate(Entry entry) {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share(PROJECT, seed(), LOG);
        LiveUser live = new LiveUser(service);
        // Two neutral clients that do not set the flag — as every record before it — put the entry in twice.
        for (int i = 0; i < 2; i++) {
            CheckoutResult checkout = service.checkout(PROJECT);
            ProjectSpace neutral = new ProjectSpace(PROJECT, checkout.project(), checkout.version());
            AbstractOperation add = new FeatureMapOperation(LIB, "mixed", true,
                    checkout.project().element(LIB).featureMap("mixed").size(), entry.neutral);
            add.apply(neutral.project());
            neutral.record(add);
            assertEquals(CommitResult.Status.COMMITTED,
                    new SynchronizationController(service, neutral).commit(LOG).status());
        }
        assertEquals(2, service.checkout(PROJECT).project().element(LIB).featureMap("mixed").stream()
                .filter(entry.neutral::equals).count(), "precondition: head holds the entry twice");

        assertEquals(UpdateResult.Status.UPDATED, live.suspended(live.controller::update).status(),
                "a duplicate at head failed the live update");
        live.library.getEObject("i0").eSet(TITLE, "still working");
        assertEquals(CommitResult.Status.COMMITTED, live.controller.commit(LOG).status());
    }

    @Test
    void theFlagCrossesTheWireAndItsAbsenceChangesNoBytes() {
        FeatureMapOperation unique = new FeatureMapOperation(LIB, "mixed", true, 0, Entry.NOTE.neutral, true);
        FeatureMapOperation bag = new FeatureMapOperation(LIB, "mixed", true, 0, Entry.NOTE.neutral);
        for (FeatureMapOperation op : List.of(unique, bag)) {
            FeatureMapOperation json = (FeatureMapOperation) WireCodec.decodeOp(WireCodec.encodeOp(op));
            FeatureMapOperation binary = (FeatureMapOperation) WireCodec.decodeOpBinary(WireCodec.encodeOpBinary(op));
            assertEquals(op.unique(), json.unique(), "JSON round trip of unique=" + op.unique());
            assertEquals(op.unique(), binary.unique(), "binary round trip of unique=" + op.unique());
            assertEquals(op.unique(), op.reverse().unique(), "the reverse keeps the flag");
        }
        Map<String, Object> encoded = WireCodec.encodeOp(bag);
        assertFalse(encoded.containsKey("unique"), "an operation without the flag encodes as it did before it");
    }

    /** A workbench-like user: a live structured project recorded by notification. */
    private static final class LiveUser {
        final ProjectSpace space;
        final XMIResource library;
        final NotificationChangeRecorder recorder;
        final SynchronizationController controller;

        LiveUser(RepositoryService service) {
            CheckoutResult checkout = service.checkout(PROJECT);
            StructuredEmfProject project = StructuredEmfProject.of(checkout.project(), List.of(PKG));
            space = new ProjectSpace(PROJECT, project, checkout.version());
            library = project.resourceFor(PKG);
            recorder = new NotificationChangeRecorder(library);
            recorder.install(() -> space);
            controller = new SynchronizationController(service, space);
        }

        void add(Entry entry) {
            FeatureMap mixed = (FeatureMap) library.getEObject("lib").eGet(MIXED);
            if (entry == Entry.NOTE) {
                mixed.add(NOTE, "read this");
            } else {
                mixed.add(CITE, library.getEObject("i0"));
            }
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

    /** A library holding two items and an empty feature map. */
    @SuppressWarnings("unchecked")
    private static Project seed() {
        EmfModelMapper mapper = new EmfModelMapper();
        XMIResource resource = (XMIResource) mapper.newResourceSet(PKG).createResource(URI.createURI("seed.xmi"));
        EObject lib = EcoreUtil.create(LIBRARY);
        resource.setID(lib, LIB.toString());
        resource.getContents().add(lib);
        for (String id : List.of("i0", "i1")) {
            EObject item = EcoreUtil.create(ITEM);
            resource.setID(item, id);
            item.eSet(TITLE, id);
            ((EList<EObject>) lib.eGet(ITEMS)).add(item);
        }
        return mapper.toStructuredProject(resource, "Library", PKG.getNsURI());
    }
}
