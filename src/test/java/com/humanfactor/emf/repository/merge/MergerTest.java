package com.humanfactor.emf.repository.merge;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import org.junit.jupiter.api.Test;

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
        assertEquals(local, r.mergedPending());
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
