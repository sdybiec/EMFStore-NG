package com.humanfactor.emf.repository.it.client.workspace;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.StructuredEmfProject;
import com.humanfactor.emf.repository.it.integrity.WellFormedness;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.model.Referrers;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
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

/**
 * <b>A live model's referrer index stays current</b>: after any edit, merge or update, the elements it says refer to an
 * item include every element a full walk finds.
 *
 * <h2>Why it needs its own guard</h2>
 * A commit that deletes something asks the project which elements refer to what it deleted, and scrubs only those
 * (design ledger, 2026-12-09). A live model answers from an inverse-reference index that EMF keeps current through
 * notifications, built when the model is opened. An index that misses one referrer leaves one dangling edge at head,
 * silently — exactly the defect the scrub exists to prevent — and no other test would see it, because every other test
 * checks the scrub's outcome on the cases it was written for. This checks the index itself, against the walk it
 * replaced, on every kind of edge and every way the model changes.
 *
 * <h2>How</h2>
 * Two live users over one library whose metamodel has every kind of edge: a reference list, a single reference, a
 * {@code String→Item} map, a feature map with a citation member and a containment member, and a bidirectional pair —
 * an item's {@code mentor} and the mentor's {@code mentees}, each the other's {@code eOpposite}, which EMF's adapter
 * leaves out of its index so the live model reads them off the target; plus containment lists to move items between. Each round one of them edits by plain EMF — retitles, adds and removes references, sets and
 * clears the single reference, puts and removes map entries, cites, uncites and reorders, holds and releases items in
 * the feature map, moves items, <b>cuts</b> items (a plain remove, which leaves other references on the detached
 * object), deletes them as the workbench does, and pastes cut items back — or syncs, so incoming spans and merges are
 * applied to the replica too. After every round, for every element and every item ever cut, the replica's index is
 * compared with {@link Referrers#byWalking}: the index must find everything the walk finds.
 *
 * <h2>Why it is not also asked to find nothing more</h2>
 * The first version asserted that anything extra was an object no longer in the model, and seed 3 refuted it within
 * thirteen rounds. The replica cut {@code i0} and pasted it back in one batch; a merge rewound and re-applied that
 * batch, and the live model built {@code i0} afresh, while the incoming span's new reference from {@code i0} had landed
 * on the object the rewind detached. The index still knows that detached object as a referrer, and reports it by its
 * id — which is an element of the model again. That is harmless by construction: the scrub re-reads each referrer's
 * own edges and removes only those that name a deleted element, so an extra id costs one look and never a removal.
 * {@link com.humanfactor.emf.repository.model.Project#referrersOf} promises exactly that much — more, never fewer — and
 * this checks the half of the promise a missed referrer would break.
 */
class TheReferrerIndexStaysCurrentTest {

    private static final LogMessage LOG = new LogMessage("test", Instant.EPOCH, "edit");
    private static final String PROJECT = "referrers";

    private static final EPackage PKG;
    private static final EClass LIBRARY;
    private static final EClass ITEM;
    private static final EAttribute TITLE;
    private static final EReference ITEMS;
    private static final EReference CHILDREN;
    private static final EReference REFS;
    private static final EReference FAVOURITE;
    private static final EReference LINKS;
    /** A bidirectional pair: an item's one mentor, and the mentor's list of mentees. EMF writes both ends. */
    private static final EReference MENTOR;
    private static final EReference MENTEES;
    private static final EAttribute MIXED;
    private static final EReference CITE;
    private static final EReference HELD;

    static {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        PKG = f.createEPackage();
        PKG.setName("refs");
        PKG.setNsURI("http://example.org/referrers");
        PKG.setNsPrefix("refs");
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
        MENTOR = reference(f, "mentor", ITEM, 1, false);
        MENTEES = reference(f, "mentees", ITEM, -1, false);
        MENTOR.setEOpposite(MENTEES);
        MENTEES.setEOpposite(MENTOR);
        ITEM.getEStructuralFeatures().addAll(List.of(TITLE, CHILDREN, REFS, FAVOURITE, LINKS, MENTOR, MENTEES));
        ITEMS = reference(f, "items", ITEM, -1, true);
        MIXED = f.createEAttribute();
        MIXED.setName("mixed");
        MIXED.setEType(EcorePackage.Literals.EFEATURE_MAP_ENTRY);
        MIXED.setUpperBound(-1);
        annotate(MIXED, "kind", "group");
        CITE = member(reference(f, "cite", ITEM, -1, false));
        HELD = member(reference(f, "held", ITEM, -1, true));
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

    private static EReference member(EReference r) {
        r.setVolatile(true);
        r.setTransient(true);
        r.setDerived(true);
        annotate(r, "group", "#mixed");
        return r;
    }

    private static void annotate(EStructuralFeature feature, String key, String value) {
        EAnnotation a = EcoreFactory.eINSTANCE.createEAnnotation();
        a.setSource(ExtendedMetaData.ANNOTATION_URI);
        a.getDetails().put(key, value);
        feature.getEAnnotations().add(a);
    }

    @Test
    void theIndexAgreesWithAWalkAfterEveryChange() {
        int checks = 0;
        for (long seed = 1; seed <= 8; seed++) {
            checks += run(seed, 60);
        }
        assertTrue(checks > 0, "nothing was compared");
    }

    /** One user: a live structured project recorded by notification, and the items it has cut and not pasted. */
    private static final class LiveUser {
        final String tag;
        final ProjectSpace space;
        final XMIResource library;
        final NotificationChangeRecorder recorder;
        final SynchronizationController controller;
        final List<EObject> clipboard = new ArrayList<>();
        int created;

        LiveUser(String tag, RepositoryService service) {
            this.tag = tag;
            CheckoutResult checkout = service.checkout(PROJECT);
            StructuredEmfProject project = StructuredEmfProject.of(checkout.project(), List.of(PKG));
            space = new ProjectSpace(PROJECT, project, checkout.version());
            library = project.resourceFor(PKG);
            recorder = new NotificationChangeRecorder(library);
            recorder.install(() -> space);
            controller = new SynchronizationController(service, space);
        }

        EObject lib() {
            return library.getEObject("lib");
        }

        <T> T suspended(Supplier<T> sync) {
            recorder.suspend();
            try {
                return sync.get();
            } finally {
                recorder.resume();
            }
        }

        void sync() {
            // RETRY-POLICY: none in the timed sense. The two users take turns on this one thread, so head cannot move
            // while this runs: a stale-base refusal is answered by one update and the retry lands. The cap is a stuck
            // detector, and exhausting it fails the test.
            for (int attempt = 0; attempt < 4; attempt++) {
                CommitResult result = controller.commit(LOG);
                if (result.status() == CommitResult.Status.COMMITTED
                        || result.status() == CommitResult.Status.NOTHING_TO_COMMIT) {
                    clipboard.clear(); // the commit resolved every cut: what is still cut is gone for good
                    return;
                }
                suspended(() -> controller.update(new PreferLocalPolicy()));
            }
            throw new AssertionError(tag + " could not commit");
        }
    }

    /** Runs one seed; returns how many (target, round) pairs were compared. */
    private int run(long seed, int rounds) {
        Random rnd = new Random(seed);
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share(PROJECT, seedProject(), LOG);
        LiveUser a = new LiveUser("a", service);
        LiveUser b = new LiveUser("b", service);
        Set<ModelElementId> everCut = new LinkedHashSet<>();
        int checks = 0;
        for (int round = 0; round < rounds; round++) {
            String what;
            switch (rnd.nextInt(6)) {
                case 0, 1 -> {
                    edit(a, rnd, everCut);
                    what = "a's edit";
                }
                case 2 -> {
                    a.sync();
                    what = "a's commit";
                }
                case 3 -> {
                    a.suspended(() -> a.controller.update(new PreferLocalPolicy()));
                    what = "a's update";
                }
                default -> {
                    edit(b, rnd, everCut);
                    b.sync();
                    what = "b's commit";
                }
            }
            checks += compare(a, everCut, "seed " + seed + ", round " + round + ", after " + what);
        }
        WellFormedness.Rules rules = WellFormedness.of(PKG);
        WellFormedness.observe("referrer-index head", "seed " + seed, WellFormedness.everyVersion(service, PROJECT, rules));
        WellFormedness.observe("referrer-index replica", "seed " + seed, WellFormedness.check(a.space.project(), rules));
        return checks;
    }

    /** The guard: for every element and every item ever cut, the index's referrers against a walk's. */
    private static int compare(LiveUser user, Set<ModelElementId> everCut, String where) {
        Project project = user.space.project();
        Set<ModelElementId> targets = new TreeSet<>(java.util.Comparator.comparing(ModelElementId::value));
        project.elementIds().forEach(targets::add);
        targets.addAll(everCut);
        int checks = 0;
        for (ModelElementId target : targets) {
            Set<ModelElementId> asked = project.referrersOf(Set.of(target));
            Set<ModelElementId> walked = Referrers.byWalking(project, Set.of(target));
            assertTrue(asked.containsAll(walked), where + ": the index missed referrers of " + target
                    + " — a walk finds " + walked + ", the index " + asked);
            checks++;
        }
        return checks;
    }

    /** One to three plain-EMF edits on the user's live library, every kind of edge, cut, delete and paste among them. */
    @SuppressWarnings("unchecked")
    private static void edit(LiveUser u, Random rnd, Set<ModelElementId> everCut) {
        int n = 1 + rnd.nextInt(3);
        for (int i = 0; i < n; i++) {
            List<EObject> items = items(u);
            if (items.isEmpty()) {
                return;
            }
            EObject item = items.get(rnd.nextInt(items.size()));
            EObject other = items.get(rnd.nextInt(items.size()));
            FeatureMap mixed = (FeatureMap) u.lib().eGet(MIXED);
            switch (rnd.nextInt(14)) {
                case 0 -> item.eSet(TITLE, u.tag + "-" + rnd.nextInt(1000));
                case 1 -> {
                    EList<EObject> refs = (EList<EObject>) item.eGet(REFS);
                    if (refs.contains(other)) {
                        refs.remove(other);
                    } else {
                        refs.add(other);
                    }
                }
                case 2 -> item.eSet(FAVOURITE, rnd.nextBoolean() ? other : null);
                case 3 -> {
                    EMap<String, EObject> links = (EMap<String, EObject>) item.eGet(LINKS);
                    String key = "k" + rnd.nextInt(3);
                    if (links.containsKey(key) && rnd.nextBoolean()) {
                        links.removeKey(key);
                    } else {
                        links.put(key, other);
                    }
                }
                case 4 -> {
                    if (!((List<?>) u.lib().eGet(CITE)).contains(other)) {
                        mixed.add(rnd.nextInt(mixed.size() + 1), CITE, other);
                    } else if (mixed.size() > 1) {
                        mixed.move(rnd.nextInt(mixed.size()), rnd.nextInt(mixed.size()));
                    }
                }
                case 5 -> {
                    if (!mixed.isEmpty()) {
                        mixed.remove(rnd.nextInt(mixed.size())); // a held item released this way is cut
                    }
                }
                case 6 -> {
                    EObject made = EcoreUtil.create(ITEM);
                    u.library.setID(made, "gen-" + u.tag + "-" + u.created++);
                    made.eSet(TITLE, "made by " + u.tag);
                    if (rnd.nextBoolean()) {
                        mixed.add(HELD, made);
                    } else {
                        ((EList<EObject>) u.lib().eGet(ITEMS)).add(made);
                    }
                }
                case 7 -> {
                    // A move into the library's list or under another item, never into its own subtree.
                    if (item.eContainmentFeature() != HELD && !EcoreUtil.isAncestor(item, other)) {
                        ((EList<EObject>) other.eGet(CHILDREN)).add(item);
                    }
                }
                case 8, 9 -> {
                    // A cut: a plain remove from wherever the item is, which leaves every other reference on it. The
                    // id is read first, because the resource clears an object's id when it is detached.
                    String id = u.library.getID(item);
                    if (item.eContainmentFeature() == HELD) {
                        ((List<EObject>) u.lib().eGet(HELD)).remove(item);
                    } else {
                        ((List<EObject>) item.eContainer().eGet(item.eContainmentFeature())).remove(item);
                    }
                    u.clipboard.add(item);
                    everCut.add(ModelElementId.fromString(id));
                }
                case 12 -> item.eSet(MENTOR, rnd.nextBoolean() && item != other ? other : null); // the single end
                case 13 -> { // the many end: EMF re-points the mentee's mentor, taking it from any previous one
                    EList<EObject> mentees = (EList<EObject>) item.eGet(MENTEES);
                    if (mentees.contains(other)) {
                        mentees.remove(other);
                    } else if (item != other) {
                        mentees.add(other);
                    }
                }
                case 10 -> {
                    if (!u.clipboard.isEmpty()) { // a paste of something cut in this batch
                        EObject pasted = u.clipboard.remove(rnd.nextInt(u.clipboard.size()));
                        ((EList<EObject>) u.lib().eGet(ITEMS)).add(pasted);
                    }
                }
                default -> {
                    if (u.library.getID(item) != null && u.library.getID(item).startsWith("gen-")) {
                        EcoreUtil.delete(item, true); // as the workbench's Delete does
                    }
                }
            }
        }
    }

    /** Every item in the library, wherever it is contained. */
    private static List<EObject> items(LiveUser u) {
        List<EObject> out = new ArrayList<>();
        u.lib().eAllContents().forEachRemaining(o -> {
            if (o.eClass() == ITEM) {
                out.add(o);
            }
        });
        return out;
    }

    /** A library of six items, one nested, with one of each kind of edge already in place. */
    @SuppressWarnings("unchecked")
    private static Project seedProject() {
        EmfModelMapper mapper = new EmfModelMapper();
        XMIResource resource = (XMIResource) mapper.newResourceSet(PKG).createResource(URI.createURI("seed.xmi"));
        EObject lib = EcoreUtil.create(LIBRARY);
        resource.setID(lib, "lib");
        resource.getContents().add(lib);
        List<EObject> made = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            EObject item = EcoreUtil.create(ITEM);
            resource.setID(item, "i" + i);
            item.eSet(TITLE, "item " + i);
            made.add(item);
        }
        ((EList<EObject>) lib.eGet(ITEMS)).addAll(made.subList(0, 5));
        ((EList<EObject>) made.get(0).eGet(CHILDREN)).add(made.get(5));
        ((EList<EObject>) made.get(1).eGet(REFS)).add(made.get(2));
        made.get(2).eSet(FAVOURITE, made.get(3));
        ((EMap<String, EObject>) made.get(3).eGet(LINKS)).put("k0", made.get(4));
        ((FeatureMap) lib.eGet(MIXED)).add(CITE, made.get(5));
        return mapper.toStructuredProject(resource, "Library", PKG.getNsURI());
    }
}
