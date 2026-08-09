package com.humanfactor.emf.repository.it.harvest;

import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.merge.PreferIncomingPolicy;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.SINGLE_REF;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.el;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.id;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.project;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Harvested from EMFStore's {@code SingleReferenceMergeTest}: setting a single reference to the same target
 * on both sides converges (no decision), while setting it to different targets is one decision resolved by
 * the policy. Run against Vellum's two-phase {@link Merger}.
 */
class SingleReferenceMergeHarvestTest {

    private final Merger merger = new Merger();

    /** A workspace seeded with the source and candidate targets, plus the local ops applied. */
    private InMemoryProject workspaceWith(List<AbstractOperation> local) {
        InMemoryProject p = project("src", "t", "p1", "p2");
        local.forEach(op -> op.apply(p));
        return p;
    }

    @Test
    void settingTheSameTargetOnBothSidesConverges() {
        // EMFStore: setSameTarget — same value, so no hard conflict and no decision.
        List<AbstractOperation> local = List.of(new SingleReferenceOperation(id("src"), SINGLE_REF, null, id("t")));
        List<AbstractOperation> incoming = List.of(new SingleReferenceOperation(id("src"), SINGLE_REF, null, id("t")));
        InMemoryProject ws = workspaceWith(local);

        MergeResult r = merger.merge(ws, local, incoming, new PreferLocalPolicy());

        assertTrue(r.isMerged());
        assertTrue(r.decisions().isEmpty());
        assertEquals(List.of(id("t")), el(ws, "src").references(SINGLE_REF));
    }

    @Test
    void settingDifferentTargetsIsOneDecisionResolvedByPolicy() {
        // EMFStore: setSameDifferentTarget — a genuine collision on the single reference.
        List<AbstractOperation> local = List.of(new SingleReferenceOperation(id("src"), SINGLE_REF, null, id("p1")));
        List<AbstractOperation> incoming = List.of(new SingleReferenceOperation(id("src"), SINGLE_REF, null, id("p2")));

        InMemoryProject wsLocal = workspaceWith(local);
        MergeResult local1 = merger.merge(wsLocal, local, incoming, new PreferLocalPolicy());
        assertEquals(1, local1.decisions().size());
        assertEquals(List.of(id("p1")), el(wsLocal, "src").references(SINGLE_REF));

        InMemoryProject wsIncoming = workspaceWith(local);
        merger.merge(wsIncoming, local, incoming, new PreferIncomingPolicy());
        assertEquals(List.of(id("p2")), el(wsIncoming, "src").references(SINGLE_REF));
    }
}
