package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiChangeRecorderTest {

    private InMemoryProject project;
    private ProjectSpace ps;
    private ApiChangeRecorder rec;

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId author = ModelElementId.fromString("author");
    private final ModelElementId a = ModelElementId.fromString("a");
    private final ModelElementId b = ModelElementId.fromString("b");

    @BeforeEach
    void setUp() {
        project = new InMemoryProject();
        ps = new ProjectSpace("p1", project);
        rec = new ApiChangeRecorder();
        rec.install(ps);
    }

    @Test
    void attributeRecordsOldAndNewValue() {
        project.addElement(ModelElement.create(book, "Book"));
        rec.setAttribute(book, "title", "EMF");
        rec.setAttribute(book, "title", "EMF, 2nd ed");

        List<AbstractOperation> ops = ps.pendingOperations();
        assertEquals(2, ops.size());
        AttributeOperation first = assertInstanceOf(AttributeOperation.class, ops.get(0));
        AttributeOperation second = assertInstanceOf(AttributeOperation.class, ops.get(1));
        assertEquals(null, first.oldValue());
        assertEquals("EMF", first.newValue());
        assertEquals("EMF", second.oldValue());
        assertEquals("EMF, 2nd ed", second.newValue());
    }

    @Test
    void createAndDeleteAreRecorded() {
        rec.create(ModelElement.create(book, "Book"));
        assertTrue(project.contains(book));
        rec.delete(book);
        assertTrue(!project.contains(book));

        List<AbstractOperation> ops = ps.pendingOperations();
        assertEquals(2, ops.size());
        assertEquals(false, assertInstanceOf(CreateDeleteOperation.class, ops.get(0)).isDelete());
        assertEquals(true, assertInstanceOf(CreateDeleteOperation.class, ops.get(1)).isDelete());
    }

    @Test
    void deleteScrubsInboundReferencesAsaReversibleComposite() {
        // book -> author via a single ref and a multi ref (with a duplicate edge); note 'a' also points at author.
        project.addElement(ModelElement.create(book, "Book"));
        project.addElement(ModelElement.create(a, "Note"));
        project.addElement(ModelElement.create(author, "Author"));
        rec.setSingleReference(book, "writtenBy", author);
        rec.addToReference(book, "tags", 0, List.of(author));
        // References are unique through the recorder, so a second recorded add of author would be a no-op. Craft the
        // duplicate inbound edge directly on the model instead, to prove the delete-scrub still clears *every*
        // occurrence (its defensive while-contains loop), even a duplicate no well-behaved recorder would produce.
        project.element(book).references("tags").add(author);
        rec.addToReference(a, "related", 0, List.of(author));
        ps.clearPending(); // focus the assertions on the delete's own operations

        rec.delete(author);

        // The element is gone and every inbound reference is scrubbed — no dangling id survives.
        assertTrue(!project.contains(author));
        assertTrue(project.element(book).references("writtenBy").isEmpty());
        assertTrue(project.element(book).references("tags").isEmpty());
        assertTrue(project.element(a).references("related").isEmpty());

        List<AbstractOperation> ops = ps.pendingOperations();
        assertEquals(1, ops.size());
        CompositeOperation c = assertInstanceOf(CompositeOperation.class, ops.get(0));
        AbstractOperation last = c.subOperations().get(c.subOperations().size() - 1);
        assertTrue(assertInstanceOf(CreateDeleteOperation.class, last).isDelete(), "the delete is the final sub-op");

        // Reversible: undoing restores the element AND every inbound reference, duplicate included.
        c.reverse().apply(project);
        assertTrue(project.contains(author));
        assertEquals(List.of(author), project.element(book).references("writtenBy"));
        assertEquals(List.of(author, author), project.element(book).references("tags"));
        assertEquals(List.of(author), project.element(a).references("related"));
    }

    @Test
    void compositeGroupsEditsIntoOneOperation() {
        project.addElement(ModelElement.create(book, "Book"));
        rec.beginComposite();
        rec.setAttribute(book, "title", "X");
        rec.setAttribute(book, "subtitle", "Y");
        rec.endComposite();

        List<AbstractOperation> ops = ps.pendingOperations();
        assertEquals(1, ops.size());
        CompositeOperation c = assertInstanceOf(CompositeOperation.class, ops.get(0));
        assertEquals(2, c.subOperations().size());
    }

    @Test
    void compositesNest() {
        project.addElement(ModelElement.create(book, "Book"));
        rec.beginComposite();
        rec.setAttribute(book, "title", "X");
        rec.beginComposite();
        rec.setAttribute(book, "subtitle", "Y");
        rec.endComposite();
        rec.endComposite();

        List<AbstractOperation> ops = ps.pendingOperations();
        assertEquals(1, ops.size());
        CompositeOperation outer = assertInstanceOf(CompositeOperation.class, ops.get(0));
        assertEquals(2, outer.subOperations().size());
        assertInstanceOf(CompositeOperation.class, outer.subOperations().get(1));
        assertEquals(2, outer.subOperationsStar().size()); // two primitive attribute ops
    }

    @Test
    void recordedPendingReplaysToCurrentState() {
        // Perform a mixed sequence of edits from an empty base...
        rec.create(ModelElement.create(book, "Book"));
        rec.setAttribute(book, "title", "EMF");
        rec.create(ModelElement.create(author, "Author"));
        rec.setAttribute(author, "name", "Ed");
        rec.setSingleReference(book, "writtenBy", author);
        rec.addToReference(book, "contributors", 0, List.of(a, b));
        rec.moveReference(book, "contributors", a, 1);

        // ...then replaying the recorded operations onto a fresh empty base must
        // reproduce the current local state exactly.
        InMemoryProject replayed = new InMemoryProject();
        for (AbstractOperation op : ps.pendingOperations()) {
            op.apply(replayed);
        }
        assertEquals(project, replayed);
    }
}
