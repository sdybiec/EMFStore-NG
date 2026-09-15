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
 * either policy — accept-local does not resurrect a remotely-deleted element. That much is a deliberate
 * simplification and is unchanged, and it is worth stating explicitly against the upstream {@code attVsDel} case.
 *
 * <h2>What this test used to assert, and why it no longer does</h2>
 * It asserted that under accept-local the edit was <b>kept as pending</b>, on the stated grounds that it is
 * "inert once the element is gone". That is true of <em>applying</em> the operation — there is nothing left to
 * apply it to — and false of <em>committing</em> it: {@code CommitValidator} walks the package and refuses an
 * operation naming an element it does not know, so the client's next commit is rejected with
 * {@code operation on unknown element (use before create)} and <b>every unrelated edit in the same package is
 * lost with it</b>. An inert operation and a poison pill are not the same thing, and the difference is the whole
 * commit.
 *
 * <p>The torture harness is what settled it. Containment gave a <em>deletable</em> element mutable state for the
 * first time — the generator had only ever edited stable seed elements, which are never deleted — and the shape
 * appeared within a few seeds, on the first tier that ran. The merge now drops such an operation in Phase 2b,
 * beside the dangling-reference scrub and the redundant-delete drop it belongs with, so the assertion below is
 * the opposite of what it once was.
 *
 * <p>The upstream simplification therefore survives in the half that was load-bearing (a delete is authoritative
 * over existence) and not in the half that was a description of an implementation detail (what remains pending
 * afterwards).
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
        assertEquals(1, r.decisions().size());        // it is still one hard decision, which is the harvest's point
        assertFalse(ws.contains(id("x")));            // the remote delete applied; x is gone
        assertTrue(r.mergedPending().isEmpty(),
                "an edit of an element the merge deleted must not survive into the package: it applies to "
                        + "nothing, and committing it is refused as use-before-create, which strands every "
                        + "unrelated edit alongside it. Was " + r.mergedPending());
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
