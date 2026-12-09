package com.humanfactor.emf.repository.it.client.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.workspace.FilesystemWorkspaceStore;
import com.humanfactor.emf.repository.client.workspace.ProjectProjection;
import com.humanfactor.emf.repository.client.workspace.ProjectSpaceHandle;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.StructuredEmfProject;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.it.integrity.WellFormedness;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.VersionId;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * <b>A replica whose project is a live EMF model reopens exactly as it was, after every sync</b> — the property
 * {@link AJournaledReplicaReopensAsItWasTest} checks on the neutral model, on the model the workbench actually opens.
 *
 * <h2>Why a second test</h2>
 * The journal records what moved the base; on the neutral model the test makes those operations itself, through
 * {@code ApiChangeRecorder} or by hand. A live model gets them another way: the user edits plain EMF objects, a
 * {@link NotificationChangeRecorder} turns the notifications into operations, and incoming spans are applied to the
 * same objects through {@link StructuredEmfProject}. A reparent there is a remove notification and an add notification
 * the recorder pairs; a map entry is an {@code EMap} entry object; a feature map is a {@link FeatureMap} whose members
 * are derived views of one group. None of that is exercised by the neutral test, and any of it could hand the journal
 * a delta that is not exactly what moved the base.
 *
 * <h2>How</h2>
 * Two users, both live, over a library whose metamodel has every kind the journal must carry: titles, cross
 * references, two containment lists on the library and one on each item (so a reparent can change parent, feature or
 * both), a {@code String→String} {@code EMap} on each item, and a feature map on the library whose members are a
 * datatype ({@code note}), a cross reference ({@code cite}) and a containment ({@code held}). The replica is durable
 * through the filesystem store and opened through the workbench's projection; after every action it is <b>closed and
 * reopened from disk</b> and must come back with the same base version, the same pending operations and the same
 * project by value. It then carries on from the reopened model, with a new recorder over it, as the workbench would.
 *
 * <p>Each test must show both users recorded every kind of operation its edits are meant to produce, so each kind
 * reached the journal through a commit and through an update; see {@link #everyKindWasExercised}.
 */
class ALiveJournaledReplicaReopensAsItWasTest {

    private static final String PROJECT = "live-journal";
    private static final LogMessage LOG = new LogMessage("test", Instant.EPOCH, "edit");
    private static final EPackage PKG;
    private static final EClass LIBRARY;
    private static final EClass ITEM;
    private static final EAttribute TITLE;
    private static final EReference REFS;
    private static final EReference CHILDREN;
    private static final EReference TAGS;
    /** A bidirectional pair: an item's mentor, and the mentor's mentees. One edit is several notifications. */
    private static final EReference MENTOR;
    private static final EReference MENTEES;
    private static final EReference ITEMS;
    private static final EReference EXTRAS;
    private static final EAttribute MIXED;
    private static final EAttribute NOTE;
    private static final EReference CITE;
    private static final EReference HELD;

    static {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        PKG = f.createEPackage();
        PKG.setName("lj");
        PKG.setNsURI("http://example.org/live-journal");
        PKG.setNsPrefix("lj");
        ITEM = f.createEClass();
        ITEM.setName("Item");
        LIBRARY = f.createEClass();
        LIBRARY.setName("Library");
        PKG.getEClassifiers().add(ITEM);
        PKG.getEClassifiers().add(LIBRARY);

        TITLE = f.createEAttribute();
        TITLE.setName("title");
        TITLE.setEType(EcorePackage.Literals.ESTRING);
        REFS = many(f.createEReference(), "refs", ITEM, false);
        CHILDREN = many(f.createEReference(), "children", ITEM, true);
        TAGS = many(f.createEReference(), "tags", EcorePackage.Literals.ESTRING_TO_STRING_MAP_ENTRY, true);
        MENTOR = f.createEReference();
        MENTOR.setName("mentor");
        MENTOR.setEType(ITEM);
        MENTEES = many(f.createEReference(), "mentees", ITEM, false);
        MENTOR.setEOpposite(MENTEES);
        MENTEES.setEOpposite(MENTOR);
        ITEM.getEStructuralFeatures().addAll(List.of(TITLE, REFS, CHILDREN, TAGS, MENTOR, MENTEES));

        ITEMS = many(f.createEReference(), "items", ITEM, true);
        EXTRAS = many(f.createEReference(), "extras", ITEM, true);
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
        CITE = member(many(f.createEReference(), "cite", ITEM, false));
        HELD = member(many(f.createEReference(), "held", ITEM, true));
        LIBRARY.getEStructuralFeatures().addAll(List.of(ITEMS, EXTRAS, MIXED, NOTE, CITE, HELD));
    }

    private static EReference many(EReference r, String name, EClass type, boolean containment) {
        r.setName(name);
        r.setEType(type);
        r.setContainment(containment);
        r.setUpperBound(-1);
        return r;
    }

    /** A member of {@link #MIXED}: a derived view of the group, as EMF's own feature maps declare one. */
    private static <F extends EStructuralFeature> F member(F feature) {
        feature.setVolatile(true);
        feature.setTransient(true);
        feature.setDerived(true);
        annotate(feature, "group", "#mixed");
        return feature;
    }

    private static void annotate(EStructuralFeature feature, String key, String value) {
        EAnnotation a = EcoreFactory.eINSTANCE.createEAnnotation();
        a.setSource(ExtendedMetaData.ANNOTATION_URI);
        a.getDetails().put(key, value);
        feature.getEAnnotations().add(a);
    }

    /** The workbench's projection, for a project whose Model node names {@link #PKG}. */
    private static final ProjectProjection LIVE = base -> StructuredEmfProject.of(base, List.of(PKG));

    /**
     * The operation kinds each user must have recorded across one test's seeds. The replica's reach the journal
     * through its commits, the other user's through the replica's updates, so a kind one user never recorded is a
     * path the test did not take.
     */
    private static final Set<String> MUST_RECORD = Set.of("AttributeOperation", "MultiReferenceOperation",
            "CreateDeleteOperation", "ReparentOperation", "MapOperation", "FeatureMapOperation",
            "FeatureMapMoveOperation");

    @TempDir Path root;

    private final Set<String> recordedByA = new HashSet<>();
    private final Set<String> recordedByB = new HashSet<>();

    @AfterEach
    void clearProperties() {
        System.clearProperty("vellum.snapshotJournal.compactEntries");
        System.clearProperty("vellum.snapshotJournal.compactBytes");
    }

    /** Each test's seeds made every kind of edit on both sides, or the test said nothing about that kind. */
    @AfterEach
    void everyKindWasExercised() {
        for (String kind : MUST_RECORD) {
            assertTrue(recordedByA.contains(kind), "the replica never recorded a " + kind
                    + ", so no commit journaled one; recorded: " + recordedByA);
            assertTrue(recordedByB.contains(kind), "the other user never recorded a " + kind
                    + ", so no update journaled one; recorded: " + recordedByB);
        }
    }

    @Test
    void reopensAsItWasAfterEverySync() throws Exception {
        for (long seed = 1; seed <= 6; seed++) {
            run(seed, 50);
        }
    }

    /** Nothing compacts, so every reopen replays the whole chain since the checkout onto the live model's base. */
    @Test
    void reopensAsItWasWhenNothingCompacts() throws Exception {
        System.setProperty("vellum.snapshotJournal.compactBytes", Long.toString(Long.MAX_VALUE));
        System.setProperty("vellum.snapshotJournal.compactEntries", Integer.toString(Integer.MAX_VALUE));
        for (long seed = 201; seed <= 204; seed++) {
            int longest = run(seed, 60);
            assertTrue(longest >= 10, "seed " + seed + " never built a chain longer than " + longest + " entries");
        }
    }

    @Test
    void reopensAsItWasWhenEveryOpenCompacts() throws Exception {
        System.setProperty("vellum.snapshotJournal.compactEntries", "0");
        for (long seed = 101; seed <= 106; seed++) {
            run(seed, 40);
        }
    }

    /** One user's live replica: a space over a structured project, a recorder over its library, a controller. */
    private static final class Replica {
        final String tag;
        final RepositoryService service;
        final Set<String> recorded;
        ProjectSpace space;
        XMIResource library;
        NotificationChangeRecorder recorder;
        SynchronizationController controller;
        int created;

        Replica(String tag, RepositoryService service, ProjectSpace space, Set<String> recorded) {
            this.tag = tag;
            this.service = service;
            this.recorded = recorded;
            adopt(space);
        }

        /** Takes over a space: a new recorder over its live library, as the workbench installs one per open. */
        void adopt(ProjectSpace next) {
            if (recorder != null) {
                recorder.uninstall();
            }
            space = next;
            library = ((StructuredEmfProject) space.project()).resourceFor(PKG);
            recorder = new NotificationChangeRecorder(library);
            recorder.install(() -> space);
            controller = new SynchronizationController(service, space);
        }

        EObject lib() {
            return library.getEObject("lib");
        }

        /** An update applies an incoming span to the live model; the recorder must not echo it as local edits. */
        <T> T suspended(Supplier<T> sync) {
            recorder.suspend();
            try {
                return sync.get();
            } finally {
                recorder.resume();
            }
        }
    }

    /** Runs one seed; returns the longest journal chain any reopen replayed. */
    private int run(long seed, int rounds) throws Exception {
        Random rnd = new Random(seed);
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share(PROJECT, seedProject(), LOG);

        Path dir = Files.createDirectories(root.resolve("seed" + seed));
        FilesystemWorkspaceStore store = new FilesystemWorkspaceStore(dir);
        CheckoutResult checkout = service.checkout(PROJECT);
        String slot = store.projectSlot(PROJECT, "a");
        ProjectSpaceHandle handle = new ProjectSpaceHandle(PROJECT, "a", new ServerRef("s"), checkout.version(), slot);
        ProjectSpace durable = new ProjectSpace(PROJECT, LIVE.project(checkout.project()), checkout.version());
        store.enableDurability(durable, handle);
        store.writeSnapshot(slot, durable.project().copy(), checkout.version());
        Replica a = new Replica("a", service, durable, recordedByA);

        CheckoutResult other = service.checkout(PROJECT);
        Replica b = new Replica("b", service,
                new ProjectSpace(PROJECT, LIVE.project(other.project()), other.version()), recordedByB);

        int journaled = 0;
        int longest = 0;
        for (int round = 0; round < rounds; round++) {
            String what;
            switch (rnd.nextInt(5)) {
                case 0 -> {
                    edit(a, rnd);
                    what = "edit";
                }
                case 1 -> {
                    sync(a);
                    what = "commit";
                }
                case 2 -> {
                    // Both overloads, as in the neutral test: each passes the delta its own way.
                    if (rnd.nextBoolean()) {
                        a.suspended(() -> a.controller.update(new PreferLocalPolicy()));
                        what = "update(policy)";
                    } else {
                        a.suspended(a.controller::update);
                        what = "update()";
                    }
                }
                default -> {
                    edit(b, rnd);
                    sync(b);
                    what = "the other user's commit";
                }
            }
            int entries = journalEntries(Path.of(slot));
            longest = Math.max(longest, entries);
            if (entries > 0) {
                journaled++;
            }
            reopenAndCompare(store, handle, a, "seed " + seed + ", round " + round + ", after " + what);
        }
        sync(a);
        a.suspended(() -> a.controller.update(new PreferLocalPolicy()));
        reopenAndCompare(store, handle, a, "seed " + seed + ", at the end");
        assertTrue(journaled > 0 || System.getProperty("vellum.snapshotJournal.compactEntries") != null,
                "seed " + seed + " never journaled a move, so it tested nothing about the journal");
        WellFormedness.Rules rules = WellFormedness.of(PKG);
        WellFormedness.observe("live-journal head", "seed " + seed, WellFormedness.everyVersion(service, PROJECT, rules));
        WellFormedness.observe("live-journal replica", "seed " + seed, WellFormedness.check(a.space.project(), rules));
        a.recorder.uninstall();
        a.space.close();
        return longest;
    }

    /** How many entries the journal holds: its framed records, counted by their length prefixes. */
    private static int journalEntries(Path dir) throws java.io.IOException {
        Path file = dir.resolve("state.journal");
        if (!Files.exists(file)) {
            return 0;
        }
        java.nio.ByteBuffer bytes = java.nio.ByteBuffer.wrap(Files.readAllBytes(file));
        int n = 0;
        for (int pos = 0; pos + 8 <= bytes.limit(); pos += 8 + bytes.getInt(pos)) {
            n++;
        }
        return n;
    }

    /** Closes the replica, reopens it from disk through the live projection, and requires it back as it was. */
    private static void reopenAndCompare(FilesystemWorkspaceStore store, ProjectSpaceHandle handle, Replica a,
                                         String where) {
        Project project = a.space.project().copy();
        VersionId base = a.space.baseVersion();
        List<AbstractOperation> pending = List.copyOf(a.space.pendingOperations());
        a.recorder.uninstall();
        a.recorder = null;
        a.space.close();
        ProjectSpace reopened = store.open(handle, LIVE);
        assertEquals(base, reopened.baseVersion(), where + ": base version");
        assertEquals(pending, reopened.pendingOperations(), where + ": pending operations");
        Project now = reopened.project().copy();
        assertTrue(project.equals(now), where + ": the reopened live model is not the one that was closed — the "
                + "journal rebuilt a different base:\n  " + String.join("\n  ", ProjectDigest.differences(project, now, 6)));
        a.adopt(reopened);
    }

    /** Commits, updating under the local policy and retrying while the other user's commit is in the way. */
    private static void sync(Replica r) {
        // RETRY-POLICY: none in the timed sense. The two users take turns on this one thread, so head cannot move
        // while this runs: a stale-base refusal is answered by one update and the retry lands. The cap is a stuck
        // detector, and exhausting it fails the test.
        for (int attempt = 0; attempt < 4; attempt++) {
            CommitResult result = r.controller.commit(LOG);
            if (result.status() == CommitResult.Status.COMMITTED
                    || result.status() == CommitResult.Status.NOTHING_TO_COMMIT) {
                return;
            }
            UpdateResult ignored = r.suspended(() -> r.controller.update(new PreferLocalPolicy()));
        }
        throw new AssertionError(r.tag + " could not commit");
    }

    /**
     * One to three edits by plain EMF on the replica's live library, recorded by its notification recorder: titles,
     * cross references, creates and deletes, reparents across parents and containment features, {@code EMap} puts
     * and removals, and feature-map adds, removes and moves.
     */
    @SuppressWarnings("unchecked")
    private static void edit(Replica r, Random rnd) {
        int n = 1 + rnd.nextInt(3);
        for (int i = 0; i < n; i++) {
            int before = r.space.pendingOperations().size();
            List<EObject> items = items(r);
            EObject item = items.get(rnd.nextInt(items.size()));
            switch (rnd.nextInt(10)) {
                case 0 -> item.eSet(TITLE, r.tag + "-" + rnd.nextInt(1000));
                case 1 -> {
                    EList<EObject> refs = (EList<EObject>) item.eGet(REFS);
                    EObject to = items.get(rnd.nextInt(items.size()));
                    if (refs.contains(to)) {
                        refs.remove(to);
                    } else {
                        refs.add(rnd.nextInt(refs.size() + 1), to);
                    }
                }
                case 2 -> createOrDelete(r, items, rnd);
                case 3 -> reparent(item, items, r, rnd);
                case 4 -> {
                    EMap<String, String> tags = (EMap<String, String>) item.eGet(TAGS);
                    String key = "k" + rnd.nextInt(4);
                    if (tags.containsKey(key) && rnd.nextInt(3) == 0) {
                        tags.removeKey(key);
                    } else {
                        tags.put(key, r.tag + "-" + rnd.nextInt(1000));
                    }
                }
                case 9 -> {
                    // Either end of the bidirectional pair; EMF writes the other end, and takes the mentee from a
                    // previous mentor first.
                    EObject other = items.get(rnd.nextInt(items.size()));
                    if (rnd.nextBoolean()) {
                        item.eSet(MENTOR, other == item || rnd.nextInt(4) == 0 ? null : other);
                    } else {
                        EList<EObject> mentees = (EList<EObject>) item.eGet(MENTEES);
                        if (mentees.contains(other)) {
                            mentees.remove(other);
                        } else if (other != item) {
                            mentees.add(rnd.nextInt(mentees.size() + 1), other);
                        }
                    }
                }
                default -> featureMapEntry(r, items, rnd);
            }
            List<AbstractOperation> pending = r.space.pendingOperations();
            for (int k = before; k < pending.size(); k++) {
                kinds(pending.get(k), r.recorded);
            }
        }
    }

    /** Records an operation's kind, and its parts' when it is a composite the recorder grouped. */
    private static void kinds(AbstractOperation op, Set<String> into) {
        into.add(op.getClass().getSimpleName());
        if (op instanceof CompositeOperation composite) {
            for (AbstractOperation part : composite.subOperations()) {
                kinds(part, into);
            }
        }
    }

    /** A new item, into the library's list or under another item; or the removal of one this user created. */
    @SuppressWarnings("unchecked")
    private static void createOrDelete(Replica r, List<EObject> items, Random rnd) {
        if (r.created > 0 && rnd.nextBoolean()) {
            EObject victim = r.library.getEObject("gen-" + r.tag + "-" + rnd.nextInt(r.created));
            if (victim != null) {
                EcoreUtil.delete(victim, true); // its cross references and feature-map citations go with it
            }
            return;
        }
        EObject made = EcoreUtil.create(ITEM);
        r.library.setID(made, "gen-" + r.tag + "-" + r.created++); // the id first, so the create carries it
        made.eSet(TITLE, "made by " + r.tag);
        EList<EObject> into = rnd.nextBoolean() ? (EList<EObject>) r.lib().eGet(ITEMS)
                : (EList<EObject>) items.get(rnd.nextInt(items.size())).eGet(CHILDREN);
        into.add(rnd.nextInt(into.size() + 1), made);
    }

    /**
     * Moves an item to a containment list it is not in — the library's two, or any other item's children — at a random
     * index. Never into its own subtree, which no user can do, and never out of the feature map, whose containment
     * member is a different kind of move.
     *
     * <p><b>Two users can still nest items in each other</b>: one moves X under Y while the other moves Y under X, each
     * legally. The first version of this test did exactly that and hung the client, so it was confined to moves that
     * could not compose a cycle (design ledger, 2026-12-09). The merge now drops a kept local move that would close a
     * cycle on a live model, and a live model refuses one it receives, so the moves are unconfined again.
     *
     * <p>That makes the pair <em>possible</em> here, not produced: with both of those guards injected away, every seed
     * below stays green, so these seeds never compose one. The fix is proven by
     * {@link TwoMovesThatNestEachOtherDoNotHangALiveClientTest}, which builds the pair on purpose.
     */
    @SuppressWarnings("unchecked")
    private static void reparent(EObject item, List<EObject> items, Replica r, Random rnd) {
        if (item.eContainmentFeature() == HELD) {
            return;
        }
        List<EList<EObject>> targets = new ArrayList<>();
        targets.add((EList<EObject>) r.lib().eGet(ITEMS));
        targets.add((EList<EObject>) r.lib().eGet(EXTRAS));
        for (EObject other : items) {
            if (!EcoreUtil.isAncestor(item, other)) {
                targets.add((EList<EObject>) other.eGet(CHILDREN));
            }
        }
        targets.removeIf(list -> list.contains(item));
        if (targets.isEmpty()) {
            return;
        }
        EList<EObject> to = targets.get(rnd.nextInt(targets.size()));
        to.add(rnd.nextInt(to.size() + 1), item);
    }

    /** Adds, removes or moves one entry of the library's feature map; always an add below two entries. */
    private static void featureMapEntry(Replica r, List<EObject> items, Random rnd) {
        FeatureMap mixed = (FeatureMap) r.lib().eGet(MIXED);
        int choice = mixed.size() < 2 ? 0 : rnd.nextInt(4); // 0 add, 1 remove, 2-3 move
        if (choice == 0) {
            int at = rnd.nextInt(mixed.size() + 1);
            switch (rnd.nextInt(3)) {
                case 0 -> mixed.add(at, NOTE, r.tag + "-" + rnd.nextInt(1000));
                case 1 -> {
                    // Both users may cite the same item at once; the merge set-unions the unique citation since
                    // 2026-12-09. Until then that failed a live update, and this test cited disjoint halves.
                    EObject cited = items.get(rnd.nextInt(items.size()));
                    if (!((List<?>) r.lib().eGet(CITE)).contains(cited)) { // a reference member is unique
                        mixed.add(at, CITE, cited);
                    }
                }
                default -> {
                    EObject held = EcoreUtil.create(ITEM);
                    r.library.setID(held, "gen-" + r.tag + "-" + r.created++);
                    held.eSet(TITLE, "held by " + r.tag);
                    mixed.add(at, HELD, held);
                }
            }
        } else if (choice == 1) {
            int at = rnd.nextInt(mixed.size());
            if (mixed.getEStructuralFeature(at) == HELD && rnd.nextBoolean()) {
                // As the workbench's Delete removes one, taking every reference to it along.
                EcoreUtil.delete((EObject) mixed.getValue(at), true);
            } else {
                // A plain remove, as the workbench's Cut does: other references to a held item stay, pointing at the
                // detached object, until the commit scrubs them. Before that scrub existed they reached head as
                // dangling edges, and this test confined itself to the Delete above (design ledger, 2026-12-09).
                mixed.remove(at);
            }
        } else {
            int from = rnd.nextInt(mixed.size());
            int to = (from + 1 + rnd.nextInt(mixed.size() - 1)) % mixed.size();
            mixed.move(to, from);
        }
    }

    /** Every item in the library, wherever it is contained. */
    private static List<EObject> items(Replica r) {
        List<EObject> out = new ArrayList<>();
        r.lib().eAllContents().forEachRemaining(o -> {
            if (o.eClass() == ITEM) {
                out.add(o);
            }
        });
        return out;
    }

    /**
     * The library, six items in its two lists with one nested under another, two tags, and a feature map that already
     * holds a note and a citation, so every kind of edit has something to work on from the first round.
     */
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
        ((EList<EObject>) lib.eGet(ITEMS)).addAll(made.subList(0, 3));
        ((EList<EObject>) lib.eGet(EXTRAS)).addAll(made.subList(3, 5));
        ((EList<EObject>) made.get(0).eGet(CHILDREN)).add(made.get(5));
        ((EMap<String, String>) made.get(1).eGet(TAGS)).put("k0", "seeded");
        ((EMap<String, String>) made.get(2).eGet(TAGS)).put("k1", "seeded");
        FeatureMap mixed = (FeatureMap) lib.eGet(MIXED);
        mixed.add(NOTE, "seeded");
        mixed.add(CITE, made.get(3));
        return mapper.toStructuredProject(resource, "Library", PKG.getNsURI());
    }
}
