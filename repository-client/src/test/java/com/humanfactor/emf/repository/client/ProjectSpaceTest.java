package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.version.VersionId;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProjectSpaceTest {

    private final ModelElementId e = ModelElementId.fromString("e");

    private ProjectSpace newSpace() {
        return new ProjectSpace("p", new InMemoryProject());
    }

    @Test
    void revertUnwindsPendingAndRestoresBase() {
        InMemoryProject project = new InMemoryProject();
        ModelElement thing = ModelElement.create(e, "Thing");
        thing.setAttribute("x", "base");
        project.addElement(thing);
        ProjectSpace ps = new ProjectSpace("p", project, VersionId.of("v1"));

        AttributeOperation edit = new AttributeOperation(e, "x", "base", "edited");
        edit.apply(ps.project());
        ps.record(edit);
        assertTrue(ps.hasPendingOperations());
        assertEquals("edited", ps.project().element(e).getAttribute("x"));

        ps.revert();

        assertFalse(ps.hasPendingOperations(), "pending is cleared");
        assertEquals("base", ps.project().element(e).getAttribute("x"), "the working copy is back at base");
    }

    @Test
    void pendingAccumulatesAndClears() {
        ProjectSpace ps = newSpace();
        assertFalse(ps.hasPendingOperations());
        ps.record(new AttributeOperation(e, "x", null, "1"));
        ps.record(new AttributeOperation(e, "x", "1", "2"));
        assertEquals(2, ps.pendingOperations().size());
        assertTrue(ps.hasPendingOperations());
        ps.clearPending();
        assertFalse(ps.hasPendingOperations());
    }

    @Test
    void aRestoredBatchComesBackPendingWithItsTokenAndUnapplied() {
        ProjectSpace ps = newSpace();
        AttributeOperation edit = new AttributeOperation(e, "x", null, "1");
        CommitToken token = new CommitToken("in-flight");

        ps.restorePending(List.of(edit), token);

        assertEquals(List.of(edit), ps.pendingOperations());
        assertEquals(token, ps.commitToken(), "a commit in flight keeps its token, so the server can tell it again");
        assertEquals(null, ps.project().element(e), "the copy already holds the edits; they are not applied twice");
    }

    @Test
    void aRestoredBatchIsNeverMergedIntoPendingEdits() {
        ProjectSpace ps = newSpace();
        ps.record(new AttributeOperation(e, "x", null, "1"));

        assertThrows(IllegalStateException.class,
                () -> ps.restorePending(List.of(new AttributeOperation(e, "y", null, "2")), new CommitToken("t")));
        assertEquals(1, ps.pendingOperations().size(), "what was pending is left as it was");
    }

    @Test
    void baseVersionRoundTrips() {
        ProjectSpace ps = newSpace();
        assertEquals(null, ps.baseVersion());
        ps.setBaseVersion(VersionId.of("v5"));
        assertEquals(VersionId.of("v5"), ps.baseVersion());
    }

    @Test
    void canonizeFlattensNestedComposite() {
        ProjectSpace ps = newSpace();
        AbstractOperation nested = new CompositeOperation(List.of(
                new AttributeOperation(e, "x", null, "1"),
                new CompositeOperation(List.of(
                        new AttributeOperation(e, "y", null, "2"),
                        new AttributeOperation(e, "z", null, "3")))));
        ps.record(nested);

        ps.canonizePending();

        List<AbstractOperation> ops = ps.pendingOperations();
        assertEquals(1, ops.size());
        CompositeOperation flat = assertInstanceOf(CompositeOperation.class, ops.get(0));
        assertEquals(3, flat.subOperations().size(), "nested composite should be flattened one level");
    }
}
