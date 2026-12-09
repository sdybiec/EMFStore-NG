package com.humanfactor.emf.repository.merge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * <b>Whichever side a conflict on one end of a bidirectional pair resolves to, the merged model holds whole pairs</b>,
 * on the neutral model a browser or command-line client merges on.
 *
 * <p>The recorder writes one edit to an {@code eOpposite} pair as an operation per end that moved, and the detector
 * grades each end on its own slot. Until 2026-12-09 a resolution kept or dropped only the end that conflicted
 * (design ledger, 2026-12-09):
 * <ul>
 *   <li>Prefer-local re-applied the local set over the incoming one and left the incoming partner's own end, so head
 *       held {@code p3.right = p0} with {@code p4.left = p3}.</li>
 *   <li>Prefer-incoming rejected the conflicting local end and kept the rest of the edit, so head held
 *       {@code p0.left = p3} with {@code p3.right = p4}.</li>
 * </ul>
 * The operations below are in the order EMF's notifications record them: the inverse ends first, then the end the
 * user wrote.
 */
class AResolvedConflictKeepsBothEndsOfAPairTest {

    private static final ModelElementId P0 = id("p0");
    private static final ModelElementId P1 = id("p1");
    private static final ModelElementId P2 = id("p2");
    private static final ModelElementId P3 = id("p3");
    private static final ModelElementId P4 = id("p4");
    private static final ModelElementId P5 = id("p5");
    private static final List<ModelElementId> PEOPLE = List.of(P0, P1, P2, P3, P4, P5);

    // ---- single with single: left / right --------------------------------------------------------------------------

    /** {@code p0.left = p1}. */
    private static InMemoryProject leftRightBase() {
        InMemoryProject p = people();
        p.element(P0).references("left").add(P1);
        p.element(P1).references("right").add(P0);
        return p;
    }

    /** The replica's {@code p0.left = p3}, taking p0 from p1. */
    private static List<AbstractOperation> p0LeavesP1ForP3() {
        return List.of(
                lr(P1, "right", P0, null),
                lr(P3, "right", null, P0),
                lr(P0, "left", P1, P3));
    }

    /** The other user's {@code p4.left = p3}: contends for p3's right. */
    private static List<AbstractOperation> p4TakesP3() {
        return List.of(
                lr(P3, "right", null, P4),
                lr(P4, "left", null, P3));
    }

    @Test
    void leftRightPreferLocal() {
        Project merged = merge(leftRightBase(), p0LeavesP1ForP3(), p4TakesP3(), new PreferLocalPolicy());
        assertPairsWhole(merged, "left", "right", false);
        assertEquals(List.of(P3), refs(merged, P0, "left"));
        assertEquals(List.of(), refs(merged, P4, "left"), "the overwritten partner is released");
    }

    @Test
    void leftRightPreferIncoming() {
        Project merged = merge(leftRightBase(), p0LeavesP1ForP3(), p4TakesP3(), new PreferIncomingPolicy());
        assertPairsWhole(merged, "left", "right", false);
        assertEquals(List.of(P3), refs(merged, P4, "left"));
        assertEquals(List.of(P1), refs(merged, P0, "left"), "the whole local edit is rejected, not one end of it");
    }

    /**
     * A rejected take leaves the base's partner in place for a later edit to overwrite. The replica gives {@code p0} to
     * {@code p4}, taking it from {@code p5}, then gives {@code p2} to {@code p5}; the other user gives {@code p4} to
     * {@code p1} first. Prefer-incoming rejects the first edit whole, so {@code p5.left} is still {@code p0} when the
     * second edit's {@code null → p2}, recorded after the first, re-applies as {@code p0 → p2}. Nothing incoming wrote
     * {@code p0.right}, and the release used to require that, so head kept {@code p0.right = p5} against
     * {@code p5.left = p2}. Found by {@code ThePairClosureRejectsWholeEditsTest}, seed 242 (design ledger, 2026-12-09).
     */
    @Test
    void leftRightARejectedTakeStillReleasesTheBasePartner() {
        InMemoryProject base = people();
        base.element(P5).references("left").add(P0);
        base.element(P0).references("right").add(P5);
        base.element(P0).references("left").add(P2);
        base.element(P2).references("right").add(P0);
        List<AbstractOperation> local = List.of(
                lr(P5, "left", P0, null), lr(P0, "right", P5, P4), lr(P4, "left", null, P0),   // p4.left = p0
                lr(P0, "left", P2, null), lr(P2, "right", P0, P5), lr(P5, "left", null, P2));  // p5.left = p2
        List<AbstractOperation> incoming = List.of(lr(P1, "right", null, P4), lr(P4, "left", null, P1));
        Project merged = merge(base, local, incoming, new PreferIncomingPolicy());
        assertPairsWhole(merged, "left", "right", false);
        assertEquals(List.of(P1), refs(merged, P4, "left"));
        assertEquals(List.of(P2), refs(merged, P5, "left"), "the second edit is kept");
        assertEquals(List.of(), refs(merged, P0, "right"), "and p0, whom p5 left, is released");
    }

    // ---- single with many: mentor / mentees ------------------------------------------------------------------------

    /** {@code p2} mentors {@code p1}. */
    private static InMemoryProject mentorBase() {
        InMemoryProject p = people();
        p.element(P1).references("mentor").add(P2);
        p.element(P2).references("mentees").add(P1);
        return p;
    }

    /** {@code p1.mentor = to}, taking p1 from p2. */
    private static List<AbstractOperation> p1MovesTo(ModelElementId to) {
        return List.of(
                new MultiReferenceOperation(P2, "mentees", true, "mentor", false, 0, List.of(P1)),
                new MultiReferenceOperation(to, "mentees", true, "mentor", true, 0, List.of(P1)),
                new SingleReferenceOperation(P1, "mentor", true, "mentees", P2, to));
    }

    @Test
    void mentorPreferLocal() {
        Project merged = merge(mentorBase(), p1MovesTo(P0), p1MovesTo(P3), new PreferLocalPolicy());
        assertPairsWhole(merged, "mentor", "mentees", true);
        assertEquals(List.of(P0), refs(merged, P1, "mentor"));
        assertEquals(List.of(), refs(merged, P3, "mentees"), "the overwritten mentor is released");
    }

    @Test
    void mentorPreferIncoming() {
        Project merged = merge(mentorBase(), p1MovesTo(P0), p1MovesTo(P3), new PreferIncomingPolicy());
        assertPairsWhole(merged, "mentor", "mentees", true);
        assertEquals(List.of(P3), refs(merged, P1, "mentor"));
        assertEquals(List.of(), refs(merged, P0, "mentees"), "the whole local edit is rejected, not one end of it");
    }

    // ---- harness -----------------------------------------------------------------------------------------------------

    /**
     * Merges {@code local} into a workspace that holds it, against {@code incoming}, and checks the result is what a
     * commit would make head: head after the incoming span, plus the merged pending, equals the merged workspace.
     */
    private static Project merge(InMemoryProject base, List<AbstractOperation> local, List<AbstractOperation> incoming,
                                 HeadlessMergePolicy policy) {
        Project workspace = base.copy();
        local.forEach(op -> op.apply(workspace));
        Project head = base.copy();
        incoming.forEach(op -> op.apply(head));
        MergeResult result = new Merger().merge(workspace, new ArrayList<>(local), incoming, policy);
        assertEquals(MergeResult.Status.MERGED, result.status());
        result.mergedPending().forEach(op -> op.apply(head));
        assertEquals(workspace, head, "head plus the merged pending, against the merged workspace");
        return workspace;
    }

    /** Every {@code one} end names an element whose {@code other} end names it back, and the converse. */
    private static void assertPairsWhole(Project p, String one, String other, boolean otherIsMany) {
        for (ModelElementId x : PEOPLE) {
            for (ModelElementId y : refs(p, x, one)) {
                assertTrue(refs(p, y, other).contains(x), x.value() + "." + one + " = " + y.value() + " but "
                        + y.value() + "." + other + " = " + names(refs(p, y, other)));
            }
            for (ModelElementId y : refs(p, x, other)) {
                assertTrue(refs(p, y, one).contains(x), x.value() + "." + other + " holds " + y.value() + " but "
                        + y.value() + "." + one + " = " + names(refs(p, y, one)));
            }
            assertTrue(refs(p, x, one).size() <= 1, x.value() + "." + one + " is single");
            assertTrue(otherIsMany || refs(p, x, other).size() <= 1, x.value() + "." + other + " is single");
        }
    }

    private static InMemoryProject people() {
        InMemoryProject p = new InMemoryProject();
        PEOPLE.forEach(id -> p.addElement(ModelElement.create(id, "Person")));
        return p;
    }

    private static SingleReferenceOperation lr(ModelElementId owner, String feature, ModelElementId from,
                                               ModelElementId to) {
        return new SingleReferenceOperation(owner, feature, true, feature.equals("left") ? "right" : "left", from, to);
    }

    private static List<ModelElementId> refs(Project p, ModelElementId owner, String feature) {
        return List.copyOf(p.element(owner).references(feature));
    }

    private static List<String> names(List<ModelElementId> ids) {
        return ids.stream().map(ModelElementId::value).toList();
    }

    private static ModelElementId id(String value) {
        return ModelElementId.fromString(value);
    }
}
