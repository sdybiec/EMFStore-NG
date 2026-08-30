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
