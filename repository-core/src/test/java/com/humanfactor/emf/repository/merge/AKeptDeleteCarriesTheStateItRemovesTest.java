package com.humanfactor.emf.repository.merge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A kept local delete is re-recorded against the state it actually removes, like every other rerecorded operation.
 *
 * <p>A {@link CreateDeleteOperation} delete carries a snapshot of each element it removes, and that snapshot is its
 * <em>old value</em>: {@code reverse()} re-creates exactly what it holds. It is taken when the delete is recorded, so
 * after a rebase it describes the local state and not the merged one. {@link MergeRerecord} corrects the old value of
 * every feature operation and, until this test, left deletes as recorded — so a merge in which the incoming span
 * changed an element the local side then deleted committed a package whose reverse restores the local version of that
 * element instead of the head's.
 *
 * <p><b>Why it took a torture soak to see it, and why this test checks against the head.</b> Reversing the whole
 * accepted history back to the base masks the error in every two-party merge: the incoming span's own reverse runs
 * next and overwrites whatever the stale snapshot restored. The design ledger records exactly that — a fix whose
 * falsification came back green against base. The property the package actually owes is narrower and stronger:
 * reversing it on the head it was committed onto restores that head. That is what each test here checks, and it
 * fails at the snapshot, on the first merge, without a third party.
 *
 * <p>The same staleness reaches the base when the snapshot carries something no later reverse removes — an edge to an
 * element whose own create is reversed first. That is the containment defect the ledger tracked from 2026-09-15 and the
 * torture harness reproduces once a shared, deletable element can be a containment parent.
 */
class AKeptDeleteCarriesTheStateItRemovesTest {

    private final ModelElementId victim = ModelElementId.fromString("victim");
    private final ModelElementId child = ModelElementId.fromString("child");
    private final ModelElementId seed = ModelElementId.fromString("seed");
    private final Merger merger = new Merger();

    private InMemoryProject base() {
        InMemoryProject p = new InMemoryProject();
        ModelElement v = ModelElement.create(victim, "Victim");
        v.setAttribute("title", "orig");
        p.addElement(v);
        p.addElement(ModelElement.create(seed, "Seed"));
        return p;
    }

    private InMemoryProject head(List<AbstractOperation> incoming) {
        InMemoryProject h = base();
        incoming.forEach(op -> op.apply(h));
        return h;
    }

    /** Applies {@code local} to a fresh base as the user would have, recording each delete from the state it saw. */
    private InMemoryProject workspace(List<AbstractOperation> local) {
        InMemoryProject ws = base();
        local.forEach(op -> op.apply(ws));
        return ws;
    }

    private static CreateDeleteOperation deleteOf(InMemoryProject state, ModelElementId... ids) {
        List<ModelElement> elements = new ArrayList<>();
        for (ModelElementId id : ids) {
            elements.add(state.element(id).deepCopy());
        }
        return new CreateDeleteOperation(elements, true);
    }

    private void assertReversesToHead(List<AbstractOperation> incoming, List<AbstractOperation> mergedPending) {
        InMemoryProject rebuilt = head(incoming);
        mergedPending.forEach(op -> op.apply(rebuilt));
        for (int i = mergedPending.size() - 1; i >= 0; i--) {
            mergedPending.get(i).reverse().apply(rebuilt);
        }
        assertEquals(head(incoming), rebuilt, "reversing mergedPending did not restore the head it was committed onto");
    }

    @Test
    void aDeleteOfAnElementTheIncomingSpanEditedCarriesTheIncomingEdit() {
        List<AbstractOperation> incoming = List.of(new AttributeOperation(victim, "title", "orig", "incoming"));
        CreateDeleteOperation delete = deleteOf(base(), victim); // recorded with title=orig
        List<AbstractOperation> local = new ArrayList<>(List.of(delete));
        InMemoryProject ws = workspace(local);

        MergeResult r = merger.merge(ws, local, incoming, new PreferLocalPolicy());

        assertEquals(List.of(deleteOf(head(incoming), victim)), r.mergedPending(),
                "the kept delete must carry the element as it stood when the delete removed it — title=incoming");
        assertReversesToHead(incoming, r.mergedPending());
    }

    @Test
    void aCascadeDeleteOfAParentTheIncomingSpanAlsoFilledCarriesBothChildren() {
        // The torture shape: the local side creates a child under a shared element and then deletes that element
        // with its subtree, while the incoming span put a child of its own there. The local snapshot names one
        // child; the element the delete removes holds two.
        List<AbstractOperation> incoming = List.of(new MultiReferenceOperation(victim, "parts", true, 0, List.of(seed)));
        AbstractOperation containedCreate = new CompositeOperation(List.of(
                new CreateDeleteOperation(List.of(ModelElement.create(child, "Child")), false),
                new MultiReferenceOperation(victim, "parts", true, 0, List.of(child))));
        InMemoryProject seen = base();
        containedCreate.apply(seen);
        List<AbstractOperation> local = new ArrayList<>(List.of(containedCreate, deleteOf(seen, victim, child)));
        InMemoryProject ws = workspace(local);

        MergeResult r = merger.merge(ws, local, incoming, new PreferLocalPolicy());

        assertReversesToHead(incoming, r.mergedPending());
    }

    @Test
    void anUncontendedDeleteIsKeptAsRecorded() {
        // Uncontended operations rebuild to themselves — the class's standing promise, which a re-capture must not
        // break by allocating an equal-but-new operation for every delete in every merge.
        List<AbstractOperation> incoming = List.of(new AttributeOperation(seed, "title", null, "elsewhere"));
        CreateDeleteOperation delete = deleteOf(base(), victim);
        List<AbstractOperation> local = new ArrayList<>(List.of(delete));
        InMemoryProject ws = workspace(local);

        MergeResult r = merger.merge(ws, local, incoming, new PreferLocalPolicy());

        assertEquals(1, r.mergedPending().size());
        assertSame(delete, r.mergedPending().get(0), "an already well-formed delete is kept as the same operation");
        assertReversesToHead(incoming, r.mergedPending());
    }
}
