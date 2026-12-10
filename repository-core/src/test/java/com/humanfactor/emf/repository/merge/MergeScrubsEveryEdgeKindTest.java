package com.humanfactor.emf.repository.merge;

import com.humanfactor.emf.repository.integrity.ReferentialIntegrityConstraint;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;
import com.humanfactor.emf.repository.operation.MapOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Delete-vs-reference reconciliation (Phase 2b) for the edge kinds that are not plain references.
 *
 * <p>{@code scrubDanglingReferences} walked {@code allReferences()} only, so a merge that deleted an element still
 * held by a feature map or a keyed map reported {@code isMerged() == true} while leaving the workspace
 * referentially inconsistent — and, because the scrub is also what the commit carries, {@code mergedPending} did
 * not repair it on re-commit either. That made this the merge-time twin of the same omission in the client's
 * delete scrub and in the constraint meant to catch both; all three walked the same quarter of the model, so none
 * could reveal the others.
 */
class MergeScrubsEveryEdgeKindTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId author = ModelElementId.fromString("author");
    private final Merger merger = new Merger();

    private InMemoryProject base() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        p.addElement(ModelElement.create(author, "Author"));
        return p;
    }

    private List<AbstractOperation> deleteAuthor() {
        return List.of(new CreateDeleteOperation(ModelElement.create(author, "Author"), true));
    }

    /**
     * Local adds one edge to {@code author}; the incoming span deletes {@code author}. The merge must scrub the
     * edge, leave nothing dangling, and carry the scrub in {@code mergedPending}.
     */
    private InMemoryProject mergeWithLocalEdge(AbstractOperation localEdge) {
        List<AbstractOperation> local = new ArrayList<>(List.of(localEdge));
        List<AbstractOperation> incoming = deleteAuthor();
        InMemoryProject ws = base();
        localEdge.apply(ws);

        MergeResult r = merger.merge(ws, local, incoming, new PreferLocalPolicy());

        assertTrue(r.isMerged(), "the merge resolves");
        assertFalse(ws.contains(author), "the incoming delete wins existence");
        assertTrue(new ReferentialIntegrityConstraint().check(ws).isEmpty(),
            "the merged workspace must be dangling-free through every path");

        // The load-bearing invariant: replaying mergedPending on the post-incoming head reproduces the workspace.
        InMemoryProject replay = base();
        for (AbstractOperation op : incoming) {
            op.apply(replay);
        }
        for (AbstractOperation op : r.mergedPending()) {
            op.apply(replay);
        }
        assertEquals(ws, replay, "committing mergedPending onto head must reproduce the local workspace");
        return ws;
    }

    /**
     * The other direction: the <b>incoming</b> span adds the edge and the <b>local</b> side deletes its target, kept
     * under prefer-local. The incoming edge is applied as head has it, so after the local delete replays it dangles,
     * and only the merge's scrub removes it. In the opposite direction a kept local edge to a deleted element is
     * dropped before it is applied, so that case never reaches the scrub; this one is what the scrub is for, and
     * until the merge began scrubbing from the overlay's removal log nothing tested it (design ledger, 2026-12-10).
     */
    private void incomingEdgeToALocallyDeletedTarget(AbstractOperation incomingEdge, String what) {
        List<AbstractOperation> local = new ArrayList<>(deleteAuthor());
        List<AbstractOperation> incoming = List.of(incomingEdge);
        InMemoryProject ws = base();
        for (AbstractOperation op : local) {
            op.apply(ws);
        }

        MergeResult r = merger.merge(ws, local, incoming, new PreferLocalPolicy());

        assertTrue(r.isMerged(), "the merge resolves");
        assertFalse(ws.contains(author), "the kept local delete wins existence");
        assertTrue(new ReferentialIntegrityConstraint().check(ws).isEmpty(), "no " + what + " is left dangling");
        InMemoryProject replay = base();
        incomingEdge.apply(replay);
        for (AbstractOperation op : r.mergedPending()) {
            op.apply(replay);
        }
        assertEquals(ws, replay, "the scrub of the incoming " + what + " is carried in mergedPending");
    }

    @Test void anIncomingReferenceToALocallyDeletedElementIsScrubbed() {
        incomingEdgeToALocallyDeletedTarget(new MultiReferenceOperation(book, "tags", true, 0, List.of(author)), "reference");
    }

    @Test void anIncomingFeatureMapEntryToALocallyDeletedElementIsScrubbed() {
        incomingEdgeToALocallyDeletedTarget(
            new FeatureMapOperation(book, "content", true, 0, FeatureMapEntry.ref("held", author)), "feature-map entry");
    }

    @Test void deleteVsFeatureMapEntryScrubsTheDanglingEntry() {
        InMemoryProject ws = mergeWithLocalEdge(
            new FeatureMapOperation(book, "content", true, 0, FeatureMapEntry.ref("held", author)));
        assertTrue(ws.element(book).featureMap("content").isEmpty(), "the dangling feature-map entry is scrubbed");
    }

    @Test void deleteVsMapValueScrubsTheDanglingEntry() {
        InMemoryProject ws = mergeWithLocalEdge(
            new MapOperation(book, "byIsbn", "isbn-1", null, MapValue.ref(author)));
        assertTrue(ws.element(book).mapValues("byIsbn").isEmpty(), "the dangling map value is scrubbed");
    }

    @Test void deleteVsMapKeyScrubsTheDanglingEntry() {
        InMemoryProject ws = mergeWithLocalEdge(
            new MapOperation(book, "byOwner", author, null, MapValue.datatype("Ada")));
        assertTrue(ws.element(book).mapValues("byOwner").isEmpty(), "the dangling map key is scrubbed");
    }

    /**
     * Several dangling feature-map entries in one merge, at non-adjacent indices with datatype entries between
     * them. The scrub removes highest index first, because a {@code FeatureMapOperation} records the index it
     * removed at and taking a lower one first shifts every entry after it — so the operations in
     * {@code mergedPending} would carry indices that no longer address what they were recorded against.
     *
     * <p>The client-side scrub has had this case since it was written; this one did not, and the two share the
     * hazard exactly. A single-entry test cannot distinguish ascending from descending removal at all.
     */
    @Test void multipleDanglingFeatureMapEntriesAreScrubbedWithValidIndices() {
        // ADJACENT dangling entries are the arrangement that matters. Ascending removal takes index i, the next
        // entry shifts down into i, and i++ steps straight over it — so a pair separated by a surviving entry
        // passes under either order and proves nothing. The first version of this test was arranged that way.
        List<AbstractOperation> local = new ArrayList<>(List.of(
            new FeatureMapOperation(book, "content", true, 0, FeatureMapEntry.datatype("note", "keep-0")),
            new FeatureMapOperation(book, "content", true, 1, FeatureMapEntry.ref("held", author)),
            new FeatureMapOperation(book, "content", true, 2, FeatureMapEntry.ref("held", author)),
            new FeatureMapOperation(book, "content", true, 3, FeatureMapEntry.datatype("note", "keep-1")),
            new FeatureMapOperation(book, "content", true, 4, FeatureMapEntry.ref("held", author)),
            new FeatureMapOperation(book, "content", true, 5, FeatureMapEntry.datatype("note", "keep-2"))));
        InMemoryProject ws = base();
        for (AbstractOperation op : local) {
            op.apply(ws);
        }

        MergeResult r = merger.merge(ws, local, deleteAuthor(), new PreferLocalPolicy());

        assertTrue(r.isMerged());
        assertFalse(ws.contains(author));
        List<FeatureMapEntry> left = ws.element(book).featureMap("content");
        assertEquals(3, left.size(), "all three dangling entries scrubbed, all three datatype entries kept");
        assertEquals("keep-0", left.get(0).value().datatype(), "surviving order preserved");
        assertEquals("keep-1", left.get(1).value().datatype());
        assertEquals("keep-2", left.get(2).value().datatype());
        assertTrue(new ReferentialIntegrityConstraint().check(ws).isEmpty());

        // The load-bearing half: replaying mergedPending on head must reproduce this, which only holds if every
        // recorded index still addresses the entry it was recorded against.
        InMemoryProject replay = base();
        for (AbstractOperation op : deleteAuthor()) {
            op.apply(replay);
        }
        for (AbstractOperation op : r.mergedPending()) {
            op.apply(replay);
        }
        assertEquals(ws, replay, "committing mergedPending onto head must reproduce the local workspace");
    }

    /** Datatype entries are not edges and must survive a delete that removes the reference entries beside them. */
    @Test void datatypeEntriesSurviveTheScrub() {
        List<AbstractOperation> local = new ArrayList<>(List.of(
            new FeatureMapOperation(book, "content", true, 0, FeatureMapEntry.datatype("note", "keep")),
            new FeatureMapOperation(book, "content", true, 1, FeatureMapEntry.ref("held", author)),
            new MapOperation(book, "byIsbn", "isbn-1", null, MapValue.datatype("keep-me"))));
        InMemoryProject ws = base();
        for (AbstractOperation op : local) {
            op.apply(ws);
        }

        MergeResult r = merger.merge(ws, local, deleteAuthor(), new PreferLocalPolicy());

        assertTrue(r.isMerged());
        assertEquals(1, ws.element(book).featureMap("content").size(), "only the referencing entry is scrubbed");
        assertEquals("keep", ws.element(book).featureMap("content").get(0).value().datatype());
        assertEquals(1, ws.element(book).mapValues("byIsbn").size(), "a datatype map value is not an edge");
        assertTrue(new ReferentialIntegrityConstraint().check(ws).isEmpty());
    }
}
