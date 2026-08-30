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
 * <b>Transitive rejection</b> (spec §8.4): when a decision resolves against the local side, the rejected
 * operations drag with them any other local operation that {@code requires} one of them — even though that
 * operation conflicted with nothing and so appears in no decision.
 *
 * <p>This is the hardest behaviour in the merger to observe, and the whole suite reached it in no test at all.
 * Two things stand between the closure and a visible effect, and both were found by asking why:
 *
 * <ul>
 *   <li><b>The create rule cannot fire.</b> {@code requires} is satisfied by "any operation referring to an
 *       element requires that element's create", but a {@code create} conflicts with <em>nothing</em> in the
 *       severity tables — not a concurrent create, not a delete, not an edit of the same element. An operation
 *       that never conflicts is never in a decision and so is never the rejected side, which leaves this half of
 *       the relation with no way to reach the closure. That premise is not left as prose here: it is asserted
 *       over every operation kind, with a canary for new ones, by
 *       {@code com.humanfactor.emf.repository.conflict.ACreateConflictsWithNothingTest}.</li>
 *   <li><b>The add rule is usually masked.</b> The other half — a remove requires an add with overlapping values
 *       — does reach it, but rejecting the add normally leaves the removed value absent from the rebased state,
 *       and Phase 2's normalizer then drops the remove as a no-op of an absent value. The merge lands in the same
 *       place with the closure or without it.</li>
 * </ul>
 *
 * <p>The fixture below is the case where the mask does not apply: the removed value was already in the base, so
 * it survives the incoming change and the remove stays well-formed. There the closure is the only thing deciding
 * the outcome.
 */
class RejectionClosureTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId t = ModelElementId.fromString("t");
    private final ModelElementId u = ModelElementId.fromString("u");
    private final Merger merger = new Merger();

    /** book.tags already holds u before either side edits. */
    private InMemoryProject base() {
        InMemoryProject p = new InMemoryProject();
        ModelElement b = ModelElement.create(book, "Book");
        b.setAttribute("title", "orig");
        b.references("tags").add(u);
        p.addElement(b);
        p.addElement(ModelElement.create(t, "Tag"));
        p.addElement(ModelElement.create(u, "Tag"));
        return p;
    }

    @Test
    void rejectingAnAddAlsoRejectsALocalRemoveThatOverlapsIt() {
        InMemoryProject ws = base();
        // Local: add {t, u} to tags, then take u off again.
        AbstractOperation add = new MultiReferenceOperation(book, "tags", true, 1, List.of(t, u));
        AbstractOperation remove = new MultiReferenceOperation(book, "tags", false, 0, List.of(u));
        List<AbstractOperation> local = new ArrayList<>(List.of(add, remove));
        add.apply(ws);
        remove.apply(ws);

        // Incoming removes t. It overlaps the local add (add-vs-remove is HARD) but is disjoint from the local
        // remove, so only the add is in contention and the remove sits in no decision.
        List<AbstractOperation> incoming = List.of(new MultiReferenceOperation(book, "tags", false, 0, List.of(t)));

        MergeResult r = merger.merge(ws, local, incoming, new PreferIncomingPolicy());

        assertEquals(1, r.decisions().size());
        assertEquals(List.of(add), r.decisions().get(0).localOperations(), "only the add was in contention");

        // The add loses, and the remove is dragged out with it because their value sets overlap. u therefore stays
        // on the reference. Without the closure the remove would survive alone and strip u — and here, unlike the
        // usual case, Phase 2 would not drop it, because u is in the base and is still present to remove.
        assertTrue(r.mergedPending().isEmpty(),
                "the local remove overlaps the rejected add and must be rejected with it");
        assertEquals(List.of(u), ws.element(book).references("tags"),
                "u survives: the only operation that would have removed it was rejected under the closure");
    }

    @Test
    void anIndependentLocalOperationIsNotDraggedOut() {
        // The boundary: the closure must reject what depends on a rejected operation and nothing else. The title
        // edit conflicts with nothing and requires nothing, so it survives a merge that rejects the add.
        InMemoryProject ws = base();
        AbstractOperation add = new MultiReferenceOperation(book, "tags", true, 1, List.of(t));
        AbstractOperation title = new AttributeOperation(book, "title", "orig", "local");
        List<AbstractOperation> local = new ArrayList<>(List.of(add, title));
        add.apply(ws);
        title.apply(ws);

        List<AbstractOperation> incoming = List.of(new MultiReferenceOperation(book, "tags", false, 0, List.of(t)));

        MergeResult r = merger.merge(ws, local, incoming, new PreferIncomingPolicy());

        assertEquals(List.of(title), r.mergedPending(),
                "an operation that requires nothing rejected survives — the closure is selective");
        assertEquals("local", ws.element(book).getAttribute("title"));
    }
}
