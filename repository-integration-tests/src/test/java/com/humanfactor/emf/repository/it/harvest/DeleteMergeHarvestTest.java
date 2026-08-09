package com.humanfactor.emf.repository.it.harvest;

import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.merge.PreferIncomingPolicy;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.NAME;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.TEST_ELEMENT;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.id;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Harvested from EMFStore's {@code DeleteMergeTest}: editing an element locally while it is deleted remotely
 * is one hard decision. Run against Vellum's two-phase {@link Merger}.
 *
 * <p><b>Property surfaced by the harvest.</b> Vellum's Merger always applies the incoming operations and only
 * chooses whether to <em>re-apply</em> the local ones. So a remote delete wins the element's existence under
 * either policy; the policy decides only whether the local edit is <em>kept as pending</em> (and it is inert
 * once the element is gone). This is a deliberate simplification — accept-local does not resurrect a
 * remotely-deleted element — worth stating explicitly against the upstream {@code attVsDel} case.
 */
class DeleteMergeHarvestTest {

    private final Merger merger = new Merger();

    /** A workspace at base ({@code x} with {@code name="old"}) plus the local ops applied. */
    private InMemoryProject workspaceWith(List<AbstractOperation> local) {
        InMemoryProject p = new InMemoryProject();
        ModelElement x = ModelElement.create(id("x"), TEST_ELEMENT);
        x.setAttribute(NAME, "old");
        p.addElement(x);
        local.forEach(op -> op.apply(p));
        return p;
    }

    private AbstractOperation deleteX() {
        return new CreateDeleteOperation(ModelElement.create(id("x"), TEST_ELEMENT), true);
    }

    @Test
    void localEditVsRemoteDeleteIsOneDecision() {
        List<AbstractOperation> local = List.of(new AttributeOperation(id("x"), NAME, "old", "local"));
        List<AbstractOperation> incoming = List.of(deleteX());
        InMemoryProject ws = workspaceWith(local);

        MergeResult r = merger.merge(ws, local, incoming, new PreferLocalPolicy());

        assertTrue(r.isMerged());
        assertEquals(1, r.decisions().size());
        assertFalse(ws.contains(id("x")));            // the remote delete applied; x is gone
        assertEquals(local, r.mergedPending());       // the local edit is kept as pending (now inert)
    }

    @Test
    void remoteDeleteWinsExistenceUnderEitherPolicy() {
        List<AbstractOperation> local = List.of(new AttributeOperation(id("x"), NAME, "old", "local"));
        List<AbstractOperation> incoming = List.of(deleteX());

        InMemoryProject wsIncoming = workspaceWith(local);
        MergeResult r = merger.merge(wsIncoming, local, incoming, new PreferIncomingPolicy());
        assertFalse(wsIncoming.contains(id("x")));    // delete wins
        assertTrue(r.mergedPending().isEmpty());      // and the local edit is dropped
    }
}
