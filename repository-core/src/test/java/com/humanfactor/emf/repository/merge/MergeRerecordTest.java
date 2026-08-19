package com.humanfactor.emf.repository.merge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Phase-2 re-recording ({@link MergeRerecord}, spec §9.3): the merger rebuilds the kept local operations well-formed
 * against the rebased state, so the committed merge package is <b>cleanly invertible</b> (design-note finding #3).
 * Each test also checks the load-bearing property directly — reversing {@code mergedPending} on the post-incoming head
 * restores that head — which is what makes reversing the whole accepted history restore the base.
 */
class MergeRerecordTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId author = ModelElementId.fromString("author");
    private final Merger merger = new Merger();

    private InMemoryProject base() {
        InMemoryProject p = new InMemoryProject();
        ModelElement b = ModelElement.create(book, "Book");
        b.setAttribute("title", "orig");
        p.addElement(b);
        p.addElement(ModelElement.create(author, "Author"));
        return p;
    }

    private InMemoryProject head(List<AbstractOperation> incoming) {
        InMemoryProject h = base();
        for (AbstractOperation op : incoming) {
            op.apply(h);
        }
        return h;
    }

    /** Reversing mergedPending on the post-incoming head must restore that head exactly (clean invertibility). */
    private void assertReversesToHead(List<AbstractOperation> incoming, List<AbstractOperation> mergedPending) {
        InMemoryProject h = head(incoming);
        InMemoryProject rebuilt = head(incoming);
        for (AbstractOperation op : mergedPending) {
            op.apply(rebuilt);
        }
        for (int i = mergedPending.size() - 1; i >= 0; i--) {
            mergedPending.get(i).reverse().apply(rebuilt);
        }
        assertEquals(h, rebuilt, "reversing mergedPending did not restore the head it was committed onto");
    }

    @Test
    void aRebasedAttributeSetIsReRecordedWithTheCorrectOldValue() {
        List<AbstractOperation> local = new ArrayList<>(List.of(new AttributeOperation(book, "title", "orig", "local")));
        List<AbstractOperation> incoming = List.of(new AttributeOperation(book, "title", "orig", "incoming"));
        InMemoryProject ws = base();
        local.forEach(op -> op.apply(ws));

        MergeResult r = merger.merge(ws, local, incoming, new PreferLocalPolicy());

        // The stale old="orig" is corrected to the value it now sits on, "incoming" — so the op is invertible.
        assertEquals(List.of(new AttributeOperation(book, "title", "incoming", "local")), r.mergedPending());
        assertReversesToHead(incoming, r.mergedPending());
    }

    @Test
    void aRedundantReferenceAddIsDroppedAsSetUnion() {
        // Base: book.tags = []. Both sides add the same target (author) to the unique reference. The incoming add
        // already put author there, so the rebasing side's add is redundant on a unique reference — keeping it would
        // duplicate author (and its reverse would remove the surviving one), so it is dropped. The references converge
        // to a single occurrence [author] (set-union), and the merge history stays invertible.
        InMemoryProject ws = base();
        AbstractOperation addLocal = new MultiReferenceOperation(book, "tags", true, 0, List.of(author));
        List<AbstractOperation> local = new ArrayList<>(List.of(addLocal));
        addLocal.apply(ws); // ws: book.tags = [author]
        List<AbstractOperation> incoming = List.of(new MultiReferenceOperation(book, "tags", true, 0, List.of(author)));

        MergeResult r = merger.merge(ws, local, incoming, new PreferLocalPolicy());

        assertTrue(r.mergedPending().isEmpty(),
                "the redundant same-value add is dropped — references are unique (set-union), not [author, author]");
        assertEquals(List.of(author), ws.element(book).references("tags"),
                "the reference holds a single occurrence");
        assertReversesToHead(incoming, r.mergedPending());
    }

    @Test
    void aDoubleRemoveDropsTheRedundantLocalRemove() {
        // Base: book.tags = [author]. Both sides remove author. The local remove is a no-op after the incoming remove;
        // keeping it would make the merge history un-invertible (its reverse re-adds author), so it is dropped.
        InMemoryProject ws = base();
        ws.element(book).references("tags").add(author);
        AbstractOperation removeLocal = new MultiReferenceOperation(book, "tags", false, 0, List.of(author));
        List<AbstractOperation> local = new ArrayList<>(List.of(removeLocal));
        removeLocal.apply(ws); // ws: book.tags = []
        List<AbstractOperation> incoming = List.of(new MultiReferenceOperation(book, "tags", false, 0, List.of(author)));

        MergeResult r = merger.merge(ws, local, incoming, new PreferLocalPolicy());

        assertTrue(r.mergedPending().isEmpty(),
                "the redundant local remove is dropped — keeping it would re-add author on reverse");
        assertTrue(ws.element(book).references("tags").isEmpty());
    }
}
