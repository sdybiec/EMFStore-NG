package com.humanfactor.emf.repository.it.harvest;

import com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.merge.PreferIncomingPolicy;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.ONE_TO_N;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.el;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.id;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.project;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Harvested from EMFStore's {@code MultiReferenceMergeTest}: an add/remove of the same element is a hard
 * decision resolved by the policy, while adds of different elements auto-merge (both survive). Run against
 * Vellum's two-phase {@link Merger}.
 */
class MultiReferenceMergeHarvestTest {

    private final Merger merger = new Merger();

    private InMemoryProject workspaceWith(List<AbstractOperation> local) {
        InMemoryProject p = project("a", "x", "y");
        local.forEach(op -> op.apply(p));
        return p;
    }

    private static AbstractOperation add(String value) {
        return new MultiReferenceOperation(id("a"), ONE_TO_N, true, 0, List.of(id(value)));
    }

    private static AbstractOperation remove(String value) {
        return new MultiReferenceOperation(id("a"), ONE_TO_N, false, 0, List.of(id(value)));
    }

    @Test
    void addVsRemoveOfTheSameElementIsResolvedByPolicy() {
        // EMFStore: addRemoveSame — a hard decision; the surviving side decides whether x ends up present.
        List<AbstractOperation> local = List.of(add("x"));
        List<AbstractOperation> incoming = List.of(remove("x"));

        InMemoryProject wsLocal = workspaceWith(local);
        MergeResult keepAdd = merger.merge(wsLocal, local, incoming, new PreferLocalPolicy());
        assertEquals(1, keepAdd.decisions().size());
        assertTrue(el(wsLocal, "a").references(ONE_TO_N).contains(id("x"))); // local add kept → present

        InMemoryProject wsIncoming = workspaceWith(local);
        merger.merge(wsIncoming, local, incoming, new PreferIncomingPolicy());
        assertFalse(el(wsIncoming, "a").references(ONE_TO_N).contains(id("x"))); // remove wins → absent
    }

    @Test
    void addsOfDifferentElementsAutoMergeWithoutADecision() {
        // EMFStore: addManyRemoveDifferentNC family — disjoint multi-reference edits are not a hard conflict.
        List<AbstractOperation> local = List.of(add("x"));
        List<AbstractOperation> incoming = List.of(add("y"));
        InMemoryProject ws = workspaceWith(local);

        // AbortOnHardConflict must NOT abort — an add/add of different elements is only a SOFT ordering concern.
        MergeResult r = merger.merge(ws, local, incoming, new AbortOnHardConflictPolicy());

        assertTrue(r.isMerged());
        assertTrue(r.decisions().isEmpty());
        assertTrue(el(ws, "a").references(ONE_TO_N).contains(id("x")));
        assertTrue(el(ws, "a").references(ONE_TO_N).contains(id("y")));
    }
}
