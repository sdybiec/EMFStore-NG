package com.humanfactor.emf.repository.it.harvest;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import org.eclipse.emf.ecore.EObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.humanfactor.emf.repository.it.harvest.NotificationHarvestSupport.id;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Harvested from EMFStore's {@code Topology1to1Test} / {@code Topology1toNTest} / {@code TopologyNto1Test} /
 * {@code TopologyNtoNTest} (changetracking.test): editing a <b>bidirectional</b> reference.
 *
 * <p><b>Finding.</b> EMFStore records one operation per bidirectional edit and relies on EMF to maintain the
 * opposite on replay. Vellum's operations do <em>not</em> auto-maintain opposites (an op sets only its own
 * feature — opposite metadata is for the conflict detector), so the recorder faithfully records <b>both</b>
 * notifications EMF fires — the primary edit and the opposite. Recording both is exactly what makes replay
 * reproduce the bidirectional state; {@link #bothRecordedOperationsReplayToTheBidirectionalState()} confirms
 * it.
 */
class TopologyNotificationHarvestTest {

    @SuppressWarnings("unchecked")
    private static List<EObject> list(EObject owner, NotificationHarvestSupport s, String feature) {
        return (List<EObject>) owner.eGet(s.f(feature));
    }

    @Test
    void oneToOneRecordsBothSides() throws Exception {
        NotificationHarvestSupport s = new NotificationHarvestSupport();
        EObject a = s.node("a");
        EObject b = s.node("b");
        s.reset();

        a.eSet(s.f("left"), b); // sets a.left=b and, via the opposite, b.right=a

        assertEquals(2, s.recorded().size());
        assertTrue(hasSingleRef(s.recorded(), "a", "left", id("b")));
        assertTrue(hasSingleRef(s.recorded(), "b", "right", id("a")));
    }

    @Test
    void oneToNAddRecordsTheAddAndTheOppositeSingleSet() throws Exception {
        NotificationHarvestSupport s = new NotificationHarvestSupport();
        EObject a = s.node("a");
        EObject b = s.node("b");
        s.reset();

        list(a, s, "oneToN").add(b); // a.oneToN += b, and b.nToOne = a

        assertEquals(2, s.recorded().size());
        assertTrue(hasMultiAdd(s.recorded(), "a", "oneToN", id("b")));
        assertTrue(hasSingleRef(s.recorded(), "b", "nToOne", id("a")));
    }

    @Test
    void nToOneSetRecordsTheSetAndTheOppositeMultiAdd() throws Exception {
        NotificationHarvestSupport s = new NotificationHarvestSupport();
        EObject a = s.node("a");
        EObject b = s.node("b");
        s.reset();

        b.eSet(s.f("nToOne"), a); // b.nToOne = a, and a.oneToN += b

        assertEquals(2, s.recorded().size());
        assertTrue(hasSingleRef(s.recorded(), "b", "nToOne", id("a")));
        assertTrue(hasMultiAdd(s.recorded(), "a", "oneToN", id("b")));
    }

    @Test
    void nToMAddRecordsAMultiAddOnEachSide() throws Exception {
        NotificationHarvestSupport s = new NotificationHarvestSupport();
        EObject a = s.node("a");
        EObject b = s.node("b");
        s.reset();

        list(a, s, "mToN").add(b); // a.mToN += b, and b.nToM += a

        assertEquals(2, s.recorded().size());
        assertTrue(hasMultiAdd(s.recorded(), "a", "mToN", id("b")));
        assertTrue(hasMultiAdd(s.recorded(), "b", "nToM", id("a")));
    }

    @Test
    void bothRecordedOperationsReplayToTheBidirectionalState() throws Exception {
        NotificationHarvestSupport s = new NotificationHarvestSupport();
        EObject a = s.node("a");
        EObject b = s.node("b");
        s.reset();
        a.eSet(s.f("left"), b);

        // Replay the recorded operations onto a fresh project seeded with a and b.
        InMemoryProject replay = new InMemoryProject();
        replay.addElement(ModelElement.create(id("a"), "Node"));
        replay.addElement(ModelElement.create(id("b"), "Node"));
        for (AbstractOperation op : s.recorded()) {
            op.apply(replay);
        }

        assertEquals(List.of(id("b")), replay.element(id("a")).references("left"));
        assertEquals(List.of(id("a")), replay.element(id("b")).references("right")); // opposite reproduced
    }

    // ---- op matchers -----------------------------------------------------------

    private static boolean hasSingleRef(List<AbstractOperation> ops, String owner, String feature, ModelElementId to) {
        return ops.stream().anyMatch(o -> o instanceof SingleReferenceOperation r
                && r.modelElementId().equals(id(owner)) && r.featureName().equals(feature)
                && to.equals(r.newValue()));
    }

    private static boolean hasMultiAdd(List<AbstractOperation> ops, String owner, String feature, ModelElementId value) {
        return ops.stream().anyMatch(o -> o instanceof MultiReferenceOperation m
                && m.modelElementId().equals(id(owner)) && m.featureName().equals(feature)
                && m.isAdd() && m.values().contains(value));
    }
}
