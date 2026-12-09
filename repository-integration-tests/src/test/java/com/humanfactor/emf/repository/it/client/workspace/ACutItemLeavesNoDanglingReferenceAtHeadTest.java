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
import com.humanfactor.emf.repository.it.integrity.WellFormedness;
import com.humanfactor.emf.repository.merge.PreferIncomingPolicy;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;

import java.time.Instant;
import java.util.ArrayList;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * <b>An item cut from a live model and never pasted leaves no reference to it at head</b>, and an item cut and pasted
 * before the commit keeps every reference to it.
 *
 * <h2>What went wrong</h2>
 * EMF's Cut is a plain remove: it detaches the item and leaves every other reference to it in place, so a paste puts
 * the item back whole. The recorder wrote the remove and the delete, and nothing for those references; the server
 * validates what operations name, not the state they leave, and accepted the batch. Head then held dangling edges. A
 * live model updated step by step kept them, as pointers to the detached object; one built fresh from head could not
 * hold them and dropped them, so two replicas of one head differed (design ledger, 2026-12-09).
 *
 * <h2>The rule, as decided</h2>
 * A commit whose batch deletes something removes every edge still naming an absent element, from the model and in the
 * batch — EMF's own rule for a save. A cut followed by a commit and only then a paste loses the references to the
 * pasted item; a cut and paste inside one batch does not, because the item is back before the commit looks.
 */
class ACutItemLeavesNoDanglingReferenceAtHeadTest {

    private static final LogMessage LOG = new LogMessage("test", Instant.EPOCH, "edit");
    private static final String PROJECT = "cut";
    private static final ModelElementId CUT = ModelElementId.fromString("cut");

    private static final EPackage PKG;
    private static final EClass LIBRARY;
    private static final EClass ITEM;
    private static final EAttribute TITLE;
    private static final EReference ITEMS;
    private static final EReference CHILDREN;
    private static final EReference REFS;
    private static final EReference FAVOURITE;
    private static final EReference LINKS;
    private static final EAttribute MIXED;
    private static final EReference CITE;
    private static final EReference HELD;

    static {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        PKG = f.createEPackage();
        PKG.setName("cut");
        PKG.setNsURI("http://example.org/cut");
        PKG.setNsPrefix("cut");
        ITEM = f.createEClass();
        ITEM.setName("Item");
        LIBRARY = f.createEClass();
        LIBRARY.setName("Library");
        PKG.getEClassifiers().addAll(List.of(ITEM, LIBRARY));
        TITLE = f.createEAttribute();
        TITLE.setName("title");
        TITLE.setEType(EcorePackage.Literals.ESTRING);
        CHILDREN = reference(f, "children", ITEM, -1, true);
        REFS = reference(f, "refs", ITEM, -1, false);
        FAVOURITE = reference(f, "favourite", ITEM, 1, false);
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
        ITEM.getEStructuralFeatures().addAll(List.of(TITLE, CHILDREN, REFS, FAVOURITE, LINKS));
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
        HELD = reference(f, "held", ITEM, -1, true);
        HELD.setVolatile(true);
        HELD.setTransient(true);
        HELD.setDerived(true);
        annotate(HELD, "group", "#mixed");
        LIBRARY.getEStructuralFeatures().addAll(List.of(ITEMS, MIXED, CITE, HELD));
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

    @Test
    @SuppressWarnings("unchecked")
    void aCutWithoutAPasteLeavesNoReferenceToTheItemAtHead() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share(PROJECT, seed(), LOG);
        LiveUser cutter = new LiveUser(service);
        LiveUser watcher = new LiveUser(service);

        EObject item = cutter.object(CUT);
        ((EList<EObject>) cutter.object(ModelElementId.fromString("lib")).eGet(ITEMS)).remove(item); // Cut
        assertEquals(CommitResult.Status.COMMITTED, cutter.controller.commit(LOG).status());

        Project head = service.checkout(PROJECT).project();
        assertEquals(List.of(), edgesTo(head, CUT), "head holds a reference to the cut item");
        assertSame(head, cutter.space.project(), "the cutter's model");
        assertEquals(UpdateResult.Status.UPDATED, watcher.suspended(watcher.controller::update).status());
        assertSame(head, watcher.space.project(), "a model updated step by step");
        assertSame(head, StructuredEmfProject.of(service.checkout(PROJECT).project(), List.of(PKG)),
                "a model built fresh from head");
    }

    /**
     * The same cut, committed after the other user's commit: refused as stale, merged, committed again.
     *
     * <p>Found by the well-formedness spike (design ledger, 2026-12-09). The refused commit had already scrubbed the
     * four edges into the batch; the merge's rewind reversed those removals while the item was still deleted, and a live
     * model cannot hold an edge to an element it does not have, so they came back as nothing. The re-apply dropped the
     * removals as no-ops, the retried commit's scrub found no referrers, and head kept all four edges while the cutter's
     * model had none.
     *
     * <p>Under prefer-incoming the other user's new edge to the item conflicts with the delete and wins, so the item
     * stays, with its references: the invariant is that head holds no edge to an element it does not have, not that the
     * cut always lands.
     */
    @ParameterizedTest(name = "other user {0}, keeping {1}")
    @CsvSource({"retitles, local", "retitles, incoming", "links, local", "links, incoming"})
    @SuppressWarnings("unchecked")
    void aCutCommittedAcrossAMergeLeavesNoReferenceToAnAbsentItem(String otherEdit, String winner) {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share(PROJECT, seed(), LOG);
        LiveUser cutter = new LiveUser(service);
        LiveUser other = new LiveUser(service);
        LiveUser watcher = new LiveUser(service);

        EObject item = cutter.object(CUT);
        ((EList<EObject>) cutter.object(ModelElementId.fromString("lib")).eGet(ITEMS)).remove(item); // Cut
        EObject keeper = other.object(ModelElementId.fromString("keeper"));
        if (otherEdit.equals("retitles")) {
            keeper.eSet(TITLE, "renamed");                                    // nothing to do with the cut
        } else {
            ((EMap<String, EObject>) keeper.eGet(LINKS)).put("second", other.object(CUT)); // a new edge to it
        }
        assertEquals(CommitResult.Status.COMMITTED, other.controller.commit(LOG).status());

        assertEquals(CommitResult.Status.REJECTED, cutter.controller.commit(LOG).status(), "behind the other user");
        cutter.suspended(() -> cutter.controller.update(winner.equals("local") ? new PreferLocalPolicy()
                : new PreferIncomingPolicy()));
        CommitResult.Status committed = cutter.controller.commit(LOG).status();
        assertTrue(committed == CommitResult.Status.COMMITTED || committed == CommitResult.Status.NOTHING_TO_COMMIT,
                "the cutter's commit after the merge: " + committed);

        Project head = service.checkout(PROJECT).project();
        boolean deleteLost = otherEdit.equals("links") && winner.equals("incoming");
        assertEquals(!deleteLost, !head.contains(CUT), "whether the cut landed");
        if (!head.contains(CUT)) {
            assertEquals(List.of(), edgesTo(head, CUT), "head holds a reference to the deleted item");
        }
        assertEquals(List.of(), WellFormedness.check(head, WellFormedness.of(PKG)), "head is well formed");
        assertSame(head, cutter.space.project(), "the cutter's model");
        assertEquals(UpdateResult.Status.UPDATED, watcher.suspended(watcher.controller::update).status());
        assertSame(head, watcher.space.project(), "a model updated step by step");
    }

    /**
     * An item held in the library's feature map is cut while the other user cites it in that same feature map. Found by
     * the well-formedness spike's referrer-index run, seed 4, after the rewind was fixed (design ledger, 2026-12-09).
     */
    @ParameterizedTest(name = "keeping {0}")
    @CsvSource({"local", "incoming"})
    @SuppressWarnings("unchecked")
    void aHeldItemCutWhileTheOtherUserCitesItLeavesNoReferenceToAnAbsentItem(String winner) {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share(PROJECT, seedHolding(), LOG);
        LiveUser cutter = new LiveUser(service);
        LiveUser other = new LiveUser(service);
        LiveUser watcher = new LiveUser(service);
        ModelElementId held = ModelElementId.fromString("held");

        ((List<?>) cutter.object(ModelElementId.fromString("lib")).eGet(HELD)).remove(cutter.object(held)); // Cut
        FeatureMap theirs = (FeatureMap) other.object(ModelElementId.fromString("lib")).eGet(MIXED);
        theirs.add(CITE, other.object(held));                                       // a citation of it
        assertEquals(CommitResult.Status.COMMITTED, other.controller.commit(LOG).status());

        assertEquals(CommitResult.Status.REJECTED, cutter.controller.commit(LOG).status(), "behind the other user");
        cutter.suspended(() -> cutter.controller.update(winner.equals("local") ? new PreferLocalPolicy()
                : new PreferIncomingPolicy()));
        CommitResult.Status committed = cutter.controller.commit(LOG).status();
        assertTrue(committed == CommitResult.Status.COMMITTED || committed == CommitResult.Status.NOTHING_TO_COMMIT,
                "the cutter's commit after the merge: " + committed);

        Project head = service.checkout(PROJECT).project();
        if (!head.contains(held)) {
            assertEquals(List.of(), edgesTo(head, held), "head holds a reference to the deleted item");
        }
        assertEquals(List.of(), WellFormedness.check(head, WellFormedness.of(PKG)), "head is well formed");
        assertSame(head, cutter.space.project(), "the cutter's model");
        assertEquals(UpdateResult.Status.UPDATED, watcher.suspended(watcher.controller::update).status());
        assertSame(head, watcher.space.project(), "a model updated step by step");
    }

    /**
     * A held item cut from a feature map that also cites it, merged past an unrelated commit. Undoing the batch has to
     * put the citation back after the held entry, where head has it: the rewind's first version put it back at the
     * position its reversal recorded, clamped, which was in front; the merge then re-recorded the removal of the held
     * entry against that order, head applied it at the wrong index, and kept entries naming the deleted item
     * (referrer-index seed 4, design ledger, 2026-12-09). The second arrangement puts the citation first, where
     * appending it would be wrong instead.
     */
    @ParameterizedTest(name = "citation {0}")
    @CsvSource({"after, ", "first, "})
    @SuppressWarnings("unchecked")
    void aHeldItemCutFromAFeatureMapThatAlsoCitesItKeepsTheFeatureMapsOrder(String citation, String unused) {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share(PROJECT, seedHoldingAndCiting(citation.equals("first")), LOG);
        LiveUser cutter = new LiveUser(service);
        LiveUser other = new LiveUser(service);
        LiveUser watcher = new LiveUser(service);
        ModelElementId held = ModelElementId.fromString("held");

        ((List<?>) cutter.object(ModelElementId.fromString("lib")).eGet(HELD)).remove(cutter.object(held)); // Cut
        other.object(ModelElementId.fromString("keeper")).eSet(TITLE, "renamed");
        assertEquals(CommitResult.Status.COMMITTED, other.controller.commit(LOG).status());

        assertEquals(CommitResult.Status.REJECTED, cutter.controller.commit(LOG).status(), "behind the other user");
        cutter.suspended(() -> cutter.controller.update(new PreferLocalPolicy()));
        assertEquals(CommitResult.Status.COMMITTED, cutter.controller.commit(LOG).status());

        Project head = service.checkout(PROJECT).project();
        assertEquals(List.of(), WellFormedness.check(head, WellFormedness.of(PKG)), "head is well formed");
        assertEquals(List.of(FeatureMapEntry.ref("cite", ModelElementId.fromString("keeper"))),
                head.element(ModelElementId.fromString("lib")).featureMap("mixed"), "head's feature map");
        assertSame(head, cutter.space.project(), "the cutter's model");
        assertEquals(UpdateResult.Status.UPDATED, watcher.suspended(watcher.controller::update).status());
        assertSame(head, watcher.space.project(), "a model updated step by step");
    }

    /** {@code lib.mixed} is {@code [cite:keeper, held:held, cite:held]}, or {@code [cite:held, cite:keeper, held:held]}. */
    @SuppressWarnings("unchecked")
    private static Project seedHoldingAndCiting(boolean citationFirst) {
        EmfModelMapper mapper = new EmfModelMapper();
        XMIResource resource = (XMIResource) mapper.newResourceSet(PKG).createResource(URI.createURI("cites.xmi"));
        EObject lib = EcoreUtil.create(LIBRARY);
        resource.setID(lib, "lib");
        resource.getContents().add(lib);
        EObject keeper = EcoreUtil.create(ITEM);
        resource.setID(keeper, "keeper");
        ((EList<EObject>) lib.eGet(ITEMS)).add(keeper);
        EObject held = EcoreUtil.create(ITEM);
        resource.setID(held, "held");
        FeatureMap mixed = (FeatureMap) lib.eGet(MIXED);
        if (citationFirst) {
            mixed.add(CITE, held);
        }
        mixed.add(CITE, keeper);
        mixed.add(HELD, held);
        if (!citationFirst) {
            mixed.add(CITE, held);
        }
        return mapper.toStructuredProject(resource, "Library", PKG.getNsURI());
    }

    /** A library holding {@code keeper}, and {@code held} inside its feature map; nothing refers to {@code held}. */
    @SuppressWarnings("unchecked")
    private static Project seedHolding() {
        EmfModelMapper mapper = new EmfModelMapper();
        XMIResource resource = (XMIResource) mapper.newResourceSet(PKG).createResource(URI.createURI("held.xmi"));
        EObject lib = EcoreUtil.create(LIBRARY);
        resource.setID(lib, "lib");
        resource.getContents().add(lib);
        EObject keeper = EcoreUtil.create(ITEM);
        resource.setID(keeper, "keeper");
        ((EList<EObject>) lib.eGet(ITEMS)).add(keeper);
        EObject held = EcoreUtil.create(ITEM);
        resource.setID(held, "held");
        ((FeatureMap) lib.eGet(MIXED)).add(HELD, held);
        return mapper.toStructuredProject(resource, "Library", PKG.getNsURI());
    }

    @Test
    @SuppressWarnings("unchecked")
    void aCutAndPasteBeforeTheCommitKeepsEveryReference() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share(PROJECT, seed(), LOG);
        LiveUser user = new LiveUser(service);
        List<String> before = edgesTo(service.checkout(PROJECT).project(), CUT);

        EObject item = user.object(CUT);
        ((EList<EObject>) user.object(ModelElementId.fromString("lib")).eGet(ITEMS)).remove(item); // Cut
        ((EList<EObject>) user.object(ModelElementId.fromString("keeper")).eGet(CHILDREN)).add(item); // Paste
        assertEquals(CommitResult.Status.COMMITTED, user.controller.commit(LOG).status());

        Project head = service.checkout(PROJECT).project();
        assertEquals(List.of(CUT), head.element(ModelElementId.fromString("keeper")).references("children"),
                "the pasted item is where it was pasted");
        // The containment edge moves with the paste; every cross reference to the item survives it.
        java.util.Set<String> crossBefore = new java.util.HashSet<>(before);
        crossBefore.remove("lib.items");
        java.util.Set<String> crossAfter = new java.util.HashSet<>(edgesTo(head, CUT));
        crossAfter.remove("keeper.children");
        assertEquals(crossBefore, crossAfter, "a paste before the commit keeps every cross reference");
        assertSame(head, user.space.project(), "the user's model");
    }

    /** Every edge in {@code project} naming {@code target}, as "owner.feature" strings. */
    private static List<String> edgesTo(Project project, ModelElementId target) {
        List<String> edges = new ArrayList<>();
        for (ModelElementId id : project.elementIds()) {
            ModelElement element = project.element(id);
            element.allReferences().forEach((feature, targets) -> {
                if (targets.contains(target)) {
                    edges.add(id + "." + feature);
                }
            });
            element.allFeatureMaps().forEach((feature, entries) -> {
                if (entries.contains(FeatureMapEntry.ref("cite", target))) {
                    edges.add(id + "." + feature);
                }
            });
            element.allMaps().forEach((feature, map) -> {
                if (map.containsValue(MapValue.ref(target))) {
                    edges.add(id + "." + feature);
                }
            });
        }
        return edges;
    }

    private static void assertSame(Project expected, Project actual, String what) {
        Project copy = actual.copy();
        assertTrue(expected.equals(copy), what + " is not head's:\n  "
                + String.join("\n  ", ProjectDigest.differences(expected, copy, 6)));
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

        EObject object(ModelElementId id) {
            return library.getEObject(id.toString());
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
     * A library holding {@code keeper} and {@code cut}, with {@code cut} named by every kind of edge: a list entry, a
     * single reference, a map value and a feature-map citation.
     */
    @SuppressWarnings("unchecked")
    private static Project seed() {
        EmfModelMapper mapper = new EmfModelMapper();
        XMIResource resource = (XMIResource) mapper.newResourceSet(PKG).createResource(URI.createURI("seed.xmi"));
        EObject lib = EcoreUtil.create(LIBRARY);
        resource.setID(lib, "lib");
        resource.getContents().add(lib);
        EObject keeper = EcoreUtil.create(ITEM);
        resource.setID(keeper, "keeper");
        EObject cut = EcoreUtil.create(ITEM);
        resource.setID(cut, CUT.toString());
        ((EList<EObject>) lib.eGet(ITEMS)).addAll(List.of(keeper, cut));
        ((EList<EObject>) keeper.eGet(REFS)).add(cut);
        keeper.eSet(FAVOURITE, cut);
        ((EMap<String, EObject>) keeper.eGet(LINKS)).put("best", cut);
        ((FeatureMap) lib.eGet(MIXED)).add(CITE, cut);
        return mapper.toStructuredProject(resource, "Library", PKG.getNsURI());
    }
}
