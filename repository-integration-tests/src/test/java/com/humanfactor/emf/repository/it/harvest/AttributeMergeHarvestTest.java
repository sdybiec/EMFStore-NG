package com.humanfactor.emf.repository.it.harvest;

import com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.merge.PreferIncomingPolicy;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.DESCRIPTION;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.NAME;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.TEST_ELEMENT;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.el;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.id;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Harvested from EMFStore's {@code AttributeMergeTest} (conflictdetection.test/merging): a collision on the
 * same attribute is one decision, resolved by the policy, while unrelated edits ride along untouched. Run
 * against Vellum's two-phase {@link Merger}.
 */
class AttributeMergeHarvestTest {

    private final Merger merger = new Merger();

    /** A workspace at base ({@code name="old"}) plus the local ops applied — what the Merger expects. */
    private InMemoryProject workspaceWith(List<AbstractOperation> local) {
        InMemoryProject p = new InMemoryProject();
        ModelElement a = ModelElement.create(id("a"), TEST_ELEMENT);
        a.setAttribute(NAME, "old");
        p.addElement(a);
        local.forEach(op -> op.apply(p));
        return p;
    }

    @Test
    void simpleAttributeCollisionPrefersLocal() {
        List<AbstractOperation> local = List.of(new AttributeOperation(id("a"), NAME, "old", "local"));
        List<AbstractOperation> incoming = List.of(new AttributeOperation(id("a"), NAME, "old", "incoming"));
        InMemoryProject ws = workspaceWith(local);

        MergeResult r = merger.merge(ws, local, incoming, new PreferLocalPolicy());

        assertTrue(r.isMerged());
        assertEquals(1, r.decisions().size());
        assertEquals("local", el(ws, "a").getAttribute(NAME));
        // The kept local edit is re-recorded well-formed against the value it now sits on ("incoming"), not the stale
        // "old", so the merge commit is cleanly invertible (spec §9.3).
        assertEquals(List.of(new AttributeOperation(id("a"), NAME, "incoming", "local")), r.mergedPending());
    }

    @Test
    void simpleAttributeCollisionPrefersIncoming() {
        List<AbstractOperation> local = List.of(new AttributeOperation(id("a"), NAME, "old", "local"));
        List<AbstractOperation> incoming = List.of(new AttributeOperation(id("a"), NAME, "old", "incoming"));
        InMemoryProject ws = workspaceWith(local);

        MergeResult r = merger.merge(ws, local, incoming, new PreferIncomingPolicy());

        assertEquals(1, r.decisions().size());
        assertEquals("incoming", el(ws, "a").getAttribute(NAME));
        assertTrue(r.mergedPending().isEmpty()); // the local edit was rejected
    }

    @Test
    void attributeCollisionAbortsLeavingTheWorkspaceUntouched() {
        List<AbstractOperation> local = List.of(new AttributeOperation(id("a"), NAME, "old", "local"));
        List<AbstractOperation> incoming = List.of(new AttributeOperation(id("a"), NAME, "old", "incoming"));
        InMemoryProject ws = workspaceWith(local); // name == "local"

        MergeResult r = merger.merge(ws, local, incoming, new AbortOnHardConflictPolicy());

        assertTrue(r.isAborted());
        assertEquals("local", el(ws, "a").getAttribute(NAME));
    }

    @Test
    void anUninvolvedEditRidesAlongsideTheResolvedCollision() {
        // EMFStore: simpleAttributeCollisionWithUninvolvedBefore/After — a disjoint edit is not part of the
        // decision and survives whichever way the collision resolves.
        List<AbstractOperation> local = List.of(
                new AttributeOperation(id("a"), NAME, "old", "local"),
                new AttributeOperation(id("a"), DESCRIPTION, null, "note"));
        List<AbstractOperation> incoming = List.of(new AttributeOperation(id("a"), NAME, "old", "incoming"));
        InMemoryProject ws = workspaceWith(local);

        MergeResult r = merger.merge(ws, local, incoming, new PreferIncomingPolicy());

        assertEquals(1, r.decisions().size());               // only the name collision is a decision
        assertEquals("incoming", el(ws, "a").getAttribute(NAME));
        assertEquals("note", el(ws, "a").getAttribute(DESCRIPTION)); // the uninvolved edit survived
        assertEquals(1, r.mergedPending().size());           // the description op was kept, the name op dropped
    }
}
