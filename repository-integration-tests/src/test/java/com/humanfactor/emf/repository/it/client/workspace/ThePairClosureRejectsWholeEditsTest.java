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
import com.humanfactor.emf.repository.conflict.Conflict;
import com.humanfactor.emf.repository.conflict.ConflictDetector;
import com.humanfactor.emf.repository.conflict.FineGrainedConflictStrategy;
import com.humanfactor.emf.repository.conflict.Severity;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.it.integrity.WellFormedness;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.merge.PreferIncomingPolicy;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.Canonization;
import com.humanfactor.emf.repository.operation.FeatureOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.Test;

/**
 * <b>How much more than the losing edits the pair closure rejects, and that what it leaves makes whole pairs</b> —
 * measured over random two-user sessions on real recorders, resolved in the other user's favour.
 *
 * <h2>Why it exists</h2>
 * Since 2026-12-09 a merge that rejects one end of a local edit to an {@code eOpposite} pair rejects every operation
 * joined to it as an end of one edit, to a fixpoint ({@code Merger.closeRejectionOverPairs}). The relation is read
 * off the operations, not off the edits the user made, so when edits chain through the same people it can reach
 * further than the edits that lost. The design ledger recorded that nothing measured how often. This does.
 *
 * <h2>What is counted</h2>
 * Each trial: the other user makes three random pair edits and commits; the replica makes {@code k} on the same base.
 * Every replica operation is tagged with the edit that recorded it, before canonization; a canonized operation that
 * merged several carries all of their tags. The <b>baseline</b> is the least rejection that keeps edits whole: every
 * edit holding an operation the policy rejected directly, or one that requires such an operation, closed over the
 * tags. The <b>closure</b> is the merge's own, called on the same inputs. Over-rejection is an edit the closure rejects
 * that the baseline keeps. The baseline over-approximates slightly where canonization merged edits, so the measured
 * over-rejection is if anything low.
 *
 * <h2>What is asserted</h2>
 * Only correctness, never a rate: after the replica's update under prefer-incoming and its commit, head holds whole
 * pairs and the replica equals head. The rates are printed, and recorded in the design ledger, because a rate is an
 * observation of this generator and not a property of the code.
 */
class ThePairClosureRejectsWholeEditsTest {

    private static final LogMessage LOG = new LogMessage("test", Instant.EPOCH, "edit");
    private static final String PROJECT = "pair-closure";
    private static final int TRIALS = 100;

    private static final EPackage PKG;
    private static final EClass CLUB;
    private static final EClass PERSON;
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
        PKG.setName("closure");
        PKG.setNsURI("http://example.org/pair-closure");
        PKG.setNsPrefix("closure");
        PERSON = f.createEClass();
        PERSON.setName("Person");
        CLUB = f.createEClass();
        CLUB.setName("Club");
        PKG.getEClassifiers().addAll(List.of(PERSON, CLUB));
        LEFT = reference(f, "left", 1);
        RIGHT = reference(f, "right", 1);
        pair(LEFT, RIGHT);
        MENTOR = reference(f, "mentor", 1);
        MENTEES = reference(f, "mentees", -1);
        pair(MENTOR, MENTEES);
        LIKES = reference(f, "likes", -1);
        LIKED_BY = reference(f, "likedBy", -1);
        pair(LIKES, LIKED_BY);
        PERSON.getEStructuralFeatures().addAll(List.of(LEFT, RIGHT, MENTOR, MENTEES, LIKES, LIKED_BY));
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

    @Test
    void measureAndCheck() throws Exception {
        System.out.println("CLOSURE people  edits  trials  conflicted  over-rejecting  lost/kept-edits  max-lost");
        long seed = 1;
        for (int people : List.of(6, 12, 24)) {
            for (int edits : List.of(1, 3, 10)) {
                Tally t = new Tally();
                for (int trial = 0; trial < TRIALS; trial++) {
                    run(seed++, people, edits, t);
                }
                System.out.printf(Locale.ROOT, "CLOSURE %6d %6d %7d %11d %15d %9d/%-6d %8d%n", people, edits, TRIALS,
                        t.conflicted, t.overRejecting, t.lostEdits, t.keptByBaseline, t.maxLost);
            }
        }
    }

    /** Counters over one configuration's trials. */
    private static final class Tally {
        int conflicted;
        int overRejecting;
        int lostEdits;
        int keptByBaseline;
        int maxLost;
    }

    private static void run(long seed, int people, int edits, Tally t) throws Exception {
        Random rnd = new Random(seed);
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share(PROJECT, seed(people, rnd), LOG);
        LiveUser replica = new LiveUser(service);
        LiveUser other = new LiveUser(service);
        LiveUser reader = new LiveUser(service);

        for (int i = 0; i < 3; i++) {
            edit(other, rnd, people);
        }
        List<AbstractOperation> incoming = Canonization.canonize(other.space.pendingOperations());
        CommitResult.Status theirs = other.controller.commit(LOG).status(); // three random edits can cancel out
        assertTrue(theirs == CommitResult.Status.COMMITTED || theirs == CommitResult.Status.NOTHING_TO_COMMIT,
                "seed " + seed + ": the other user's commit: " + theirs);

        Map<AbstractOperation, Integer> editOf = new IdentityHashMap<>();
        for (int e = 0; e < edits; e++) {
            int before = replica.space.pendingOperations().size();
            edit(replica, rnd, people);
            List<AbstractOperation> raw = replica.space.pendingOperations();
            for (AbstractOperation op : raw.subList(before, raw.size())) {
                editOf.put(op, e);
            }
        }
        List<AbstractOperation> raw = replica.space.pendingOperations();
        List<AbstractOperation> local = Canonization.canonize(raw);
        Map<AbstractOperation, Set<Integer>> tags = tags(local, raw, editOf);

        ConflictDetector detector = new ConflictDetector(new FineGrainedConflictStrategy());
        Set<AbstractOperation> direct = identitySet();
        for (Conflict c : detector.detect(incoming, local).conflicts()) {
            if (c.severity() == Severity.HARD) {
                direct.add(c.local()); // prefer-incoming rejects the local side of every decision
            }
        }
        if (!direct.isEmpty()) {
            t.conflicted++;
            invoke("closeRejectionUnderRequires", new Class<?>[] {ConflictDetector.class, Set.class, List.class},
                    detector, direct, local);
            Set<Integer> baselineEdits = new LinkedHashSet<>();
            direct.forEach(op -> baselineEdits.addAll(tags.get(op)));
            boolean grew = true;
            while (grew) { // a merged operation carries several edits; rejecting one rejects all it carries
                grew = false;
                for (AbstractOperation op : local) {
                    Set<Integer> its = tags.get(op);
                    if (!Collections.disjoint(its, baselineEdits) && baselineEdits.addAll(its)) {
                        grew = true;
                    }
                }
            }
            Set<AbstractOperation> closure = identitySet();
            closure.addAll(direct);
            invoke("closeRejectionOverPairs", new Class<?>[] {Set.class, List.class}, closure, local);
            Set<Integer> closureEdits = new LinkedHashSet<>();
            closure.forEach(op -> closureEdits.addAll(tags.get(op)));
            closureEdits.removeAll(baselineEdits);
            Set<Integer> present = new LinkedHashSet<>();
            local.forEach(op -> present.addAll(tags.get(op)));
            present.removeAll(baselineEdits);
            t.keptByBaseline += present.size();
            t.lostEdits += closureEdits.size();
            t.maxLost = Math.max(t.maxLost, closureEdits.size());
            if (!closureEdits.isEmpty()) {
                t.overRejecting++;
            }
        }

        // Correctness, whatever the rate: the real merge, the commit, and a reader.
        replica.suspended(() -> replica.controller.update(new PreferIncomingPolicy()));
        CommitResult.Status committed = replica.controller.commit(LOG).status();
        assertTrue(committed == CommitResult.Status.COMMITTED || committed == CommitResult.Status.NOTHING_TO_COMMIT,
                "seed " + seed + ": the replica's commit after the merge: " + committed);
        Project head = service.checkout(PROJECT).project();
        String where = "seed " + seed + " (" + people + " people, " + edits + " edits)";
        assertPairsWhole(head, people, where);
        assertSame(head, replica.space.project(), where + ": the replica against head");
        reader.suspended(reader.controller::update);
        WellFormedness.observe("pair-closure head", where, WellFormedness.everyVersion(service, PROJECT, WellFormedness.of(PKG)));
        assertSame(head, reader.space.project(), where + ": a third live user against head");
    }

    /** Each canonized operation's edits: its own tag, or, if canonization merged it, every edit that wrote its slot. */
    private static Map<AbstractOperation, Set<Integer>> tags(List<AbstractOperation> local, List<AbstractOperation> raw,
                                                             Map<AbstractOperation, Integer> editOf) {
        Map<AbstractOperation, Set<Integer>> tags = new IdentityHashMap<>();
        for (AbstractOperation op : local) {
            Set<Integer> its = new LinkedHashSet<>();
            Integer own = editOf.get(op);
            if (own != null) {
                its.add(own);
            } else if (op instanceof FeatureOperation f) {
                for (AbstractOperation r : raw) {
                    if (r instanceof FeatureOperation g && g.modelElementId().equals(f.modelElementId())
                            && g.featureName().equals(f.featureName())) {
                        its.add(editOf.get(r));
                    }
                }
            }
            tags.put(op, its);
        }
        return tags;
    }

    private static void invoke(String name, Class<?>[] types, Object... args) throws Exception {
        Method m = Merger.class.getDeclaredMethod(name, types);
        m.setAccessible(true);
        m.invoke(null, args);
    }

    private static Set<AbstractOperation> identitySet() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    /** One random edit to one end of one of the three pairs, made through plain EMF and recorded. */
    @SuppressWarnings("unchecked")
    private static void edit(LiveUser u, Random rnd, int people) {
        EObject x = u.at(rnd.nextInt(people));
        EObject y = u.at(rnd.nextInt(people));
        if (x == y) {
            y = null;
        }
        switch (rnd.nextInt(6)) {
            case 0 -> x.eSet(LEFT, y);
            case 1 -> x.eSet(RIGHT, y);
            case 2 -> x.eSet(MENTOR, y);
            case 3 -> listEdit((EList<EObject>) x.eGet(MENTEES), y, rnd);
            case 4 -> listEdit((EList<EObject>) x.eGet(LIKES), y, rnd);
            default -> listEdit((EList<EObject>) x.eGet(LIKED_BY), y, rnd);
        }
    }

    /** Adds {@code y} at a random position, or removes it if present, or removes a random member if {@code y} is none. */
    private static void listEdit(EList<EObject> list, EObject y, Random rnd) {
        if (y == null) {
            if (!list.isEmpty()) {
                list.remove(rnd.nextInt(list.size()));
            }
        } else if (list.contains(y)) {
            list.remove(y);
        } else {
            list.add(rnd.nextInt(list.size() + 1), y);
        }
    }

    private static void assertPairsWhole(Project project, int people, String where) {
        for (String[] pair : new String[][] {{"left", "right"}, {"mentor", "mentees"}, {"likes", "likedBy"}}) {
            for (int i = 0; i < people; i++) {
                ModelElementId x = ModelElementId.fromString("p" + i);
                for (String[] ends : new String[][] {pair, {pair[1], pair[0]}}) {
                    for (ModelElementId y : project.element(x).references(ends[0])) {
                        assertTrue(project.element(y).references(ends[1]).contains(x), where + ": " + x.value() + "."
                                + ends[0] + " names " + y.value() + " but " + y.value() + "." + ends[1] + " = "
                                + project.element(y).references(ends[1]));
                    }
                }
            }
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

        <T> T suspended(java.util.function.Supplier<T> sync) {
            recorder.suspend();
            try {
                return sync.get();
            } finally {
                recorder.resume();
            }
        }
    }

    /** A club whose people start half paired: some lefts, some mentors, some likes, chosen by the trial's seed. */
    @SuppressWarnings("unchecked")
    private static Project seed(int people, Random rnd) {
        EmfModelMapper mapper = new EmfModelMapper();
        XMIResource resource = (XMIResource) mapper.newResourceSet(PKG).createResource(URI.createURI("seed.xmi"));
        EObject club = EcoreUtil.create(CLUB);
        resource.setID(club, "club");
        resource.getContents().add(club);
        List<EObject> all = new ArrayList<>();
        for (int i = 0; i < people; i++) {
            EObject person = EcoreUtil.create(PERSON);
            resource.setID(person, "p" + i);
            ((EList<EObject>) club.eGet(MEMBERS)).add(person);
            all.add(person);
        }
        for (int i = 0; i < people; i++) {
            EObject x = all.get(i);
            EObject y = all.get(rnd.nextInt(people));
            if (y == x) {
                continue;
            }
            switch (rnd.nextInt(3)) {
                case 0 -> x.eSet(LEFT, y);
                case 1 -> x.eSet(MENTOR, y);
                default -> ((EList<EObject>) x.eGet(LIKES)).add(y);
            }
        }
        return mapper.toStructuredProject(resource, "Club", PKG.getNsURI());
    }
}
