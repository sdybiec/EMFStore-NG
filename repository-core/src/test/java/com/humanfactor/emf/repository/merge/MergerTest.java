package com.humanfactor.emf.repository.merge;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.Canonization;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MergerTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId author = ModelElementId.fromString("author");
    private final Merger merger = new Merger();

    /** A workspace whose state is base (title="orig") + the given local ops applied. */
    private InMemoryProject workspaceWith(List<AbstractOperation> local) {
        InMemoryProject p = new InMemoryProject();
        ModelElement b = ModelElement.create(book, "Book");
        b.setAttribute("title", "orig");
        p.addElement(b);
        for (AbstractOperation op : local) {
            op.apply(p);
        }
        return p;
    }

    private Object title(InMemoryProject p) {
        return p.element(book).getAttribute("title");
    }

    @Test
    void preferLocalKeepsLocalValue() {
        List<AbstractOperation> local = List.of(new AttributeOperation(book, "title", "orig", "local"));
        List<AbstractOperation> incoming = List.of(new AttributeOperation(book, "title", "orig", "incoming"));
        InMemoryProject ws = workspaceWith(local);

        MergeResult r = merger.merge(ws, local, incoming, new PreferLocalPolicy());
        assertTrue(r.isMerged());
        assertEquals(1, r.decisions().size());
        assertEquals("local", title(ws));
        // PreferLocal keeps the local edit, but re-recorded well-formed against the value it now sits on: its old value
        // is the incoming "incoming", not the stale "orig", so the merge commit is cleanly invertible (spec §9.3).
        assertEquals(List.of(new AttributeOperation(book, "title", "incoming", "local")), r.mergedPending());
    }

    @Test
    void preferIncomingDropsLocalOp() {
        List<AbstractOperation> local = List.of(new AttributeOperation(book, "title", "orig", "local"));
        List<AbstractOperation> incoming = List.of(new AttributeOperation(book, "title", "orig", "incoming"));
        InMemoryProject ws = workspaceWith(local);

        MergeResult r = merger.merge(ws, local, incoming, new PreferIncomingPolicy());
        assertTrue(r.isMerged());
        assertEquals("incoming", title(ws));
        assertTrue(r.mergedPending().isEmpty());
    }

    @Test
    void abortLeavesWorkspaceUntouched() {
        List<AbstractOperation> local = List.of(new AttributeOperation(book, "title", "orig", "local"));
        List<AbstractOperation> incoming = List.of(new AttributeOperation(book, "title", "orig", "incoming"));
        InMemoryProject ws = workspaceWith(local); // title == "local"

        MergeResult r = merger.merge(ws, local, incoming, new AbortOnHardConflictPolicy());
        assertTrue(r.isAborted());
        assertEquals("local", title(ws), "aborted merge must not mutate the workspace");
    }

    @Test
    void disjointChangesAutoMergeWithoutDecisions() {
        List<AbstractOperation> local = List.of(new AttributeOperation(book, "subtitle", null, "local-sub"));
        List<AbstractOperation> incoming = List.of(new AttributeOperation(book, "title", "orig", "incoming"));
        InMemoryProject ws = workspaceWith(local);

        // Even AbortOnHardConflict must NOT abort — there are no hard conflicts.
        MergeResult r = merger.merge(ws, local, incoming, new AbortOnHardConflictPolicy());
        assertTrue(r.isMerged());
        assertTrue(r.decisions().isEmpty());
        assertEquals("incoming", title(ws));
        assertEquals("local-sub", ws.element(book).getAttribute("subtitle"));
        assertEquals(local, r.mergedPending());
    }

    @Test
    void canonizingaNetZeroLocalEditChangesTheMergeResult() {
        // A local edit that nets to nothing (orig→X→orig), against incoming that sets the same feature.
        List<AbstractOperation> rawLocal = List.of(
                new AttributeOperation(book, "title", "orig", "X"),
                new AttributeOperation(book, "title", "X", "orig"));
        List<AbstractOperation> incoming = List.of(new AttributeOperation(book, "title", "orig", "incoming"));

        // Raw: keep-local re-applies the transient edits on top of incoming (Phase 2 rerecord) and clobbers it
        // back to "orig" — even though the user made no net change to the title.
        InMemoryProject rawWs = workspaceWith(rawLocal); // title == "orig" (net-zero)
        MergeResult rawResult = merger.merge(rawWs, new ArrayList<>(rawLocal), incoming, new PreferLocalPolicy());
        assertTrue(rawResult.isMerged());
        assertEquals("orig", title(rawWs), "raw net-zero local clobbers incoming");
        assertEquals(2, rawResult.mergedPending().size());

        // Canonized (what SynchronizationController.update now passes): the local edit collapses to nothing,
        // so there is no conflict and incoming stands. The merge OUTCOME differs — for the better.
        List<AbstractOperation> canonizedLocal = Canonization.canonize(rawLocal);
        assertTrue(canonizedLocal.isEmpty(), "the net-zero local edit canonizes away");
        InMemoryProject canonWs = workspaceWith(rawLocal); // same workspace state (title == "orig")
        MergeResult canonResult = merger.merge(canonWs, new ArrayList<>(canonizedLocal), incoming, new PreferLocalPolicy());
        assertTrue(canonResult.isMerged());
        assertEquals("incoming", title(canonWs), "canonized (empty) local lets incoming stand");
        assertTrue(canonResult.mergedPending().isEmpty());
    }

    @Test
    void canonizingaRealLocalChangeKeepsTheMergeStateAndMinimizesPending() {
        // A redundant-but-real local change (orig→a→b, net orig→b) against a disjoint incoming edit.
        List<AbstractOperation> rawLocal = List.of(
                new AttributeOperation(book, "title", "orig", "a"),
                new AttributeOperation(book, "title", "a", "b"));
        List<AbstractOperation> incoming = List.of(new AttributeOperation(book, "subtitle", null, "inc"));

        InMemoryProject rawWs = workspaceWith(rawLocal); // title == "b"
        MergeResult rawResult = merger.merge(rawWs, new ArrayList<>(rawLocal), incoming, new AbortOnHardConflictPolicy());
        assertEquals("b", title(rawWs));
        assertEquals(2, rawResult.mergedPending().size());

        // Canonized local reaches the identical merged STATE (title=b, subtitle=inc)...
        List<AbstractOperation> canonizedLocal = Canonization.canonize(rawLocal); // [title orig→b]
        InMemoryProject canonWs = workspaceWith(rawLocal); // same workspace state (title == "b")
        MergeResult canonResult = merger.merge(canonWs, new ArrayList<>(canonizedLocal), incoming, new AbortOnHardConflictPolicy());
        assertEquals("b", title(canonWs));
        assertEquals("inc", canonWs.element(book).getAttribute("subtitle"));
        // ...but records a minimal pending (one op, not two). For a real change, only the recording shrinks.
        assertEquals(1, canonResult.mergedPending().size());
    }

    @Test
    void rejectReferenceOpInFavorOfIncomingDelete() {
        // Base already contains 'author'; local sets book.writtenBy -> author.
        InMemoryProject ws = new InMemoryProject();
        ModelElement b = ModelElement.create(book, "Book");
        b.setAttribute("title", "orig");
        ws.addElement(b);
        ws.addElement(ModelElement.create(author, "Author"));

        AbstractOperation setRef = new SingleReferenceOperation(book, "writtenBy", null, author);
        List<AbstractOperation> local = List.of(setRef);
        setRef.apply(ws); // workspace = base + local

        // incoming deletes 'author' → hard conflict with the local reference naming it
        AbstractOperation deleteAuthor = new CreateDeleteOperation(ModelElement.create(author, "Author"), true);
        List<AbstractOperation> incoming = List.of(deleteAuthor);

        MergeResult r = merger.merge(ws, local, incoming, new PreferIncomingPolicy());
        assertTrue(r.isMerged());
        assertEquals(1, r.decisions().size());
        assertTrue(r.mergedPending().isEmpty(), "local reference op rejected");
        assertFalse(ws.contains(author), "incoming delete wins");
        assertTrue(ws.element(book).references("writtenBy").isEmpty());
    }
}
