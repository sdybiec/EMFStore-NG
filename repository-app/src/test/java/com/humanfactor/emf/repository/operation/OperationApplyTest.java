package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Verifies the effect of each operation type's {@code apply} (spec §4.2). */
class OperationApplyTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId a = ModelElementId.fromString("a");
    private final ModelElementId b = ModelElementId.fromString("b");
    private final ModelElementId c = ModelElementId.fromString("c");

    private InMemoryProject projectWithBook() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    @Test
    void attributeOperationSetsValue() {
        InMemoryProject p = projectWithBook();
        new AttributeOperation(book, "title", null, "EMF").apply(p);
        assertEquals("EMF", p.element(book).getAttribute("title"));
    }

    @Test
    void createAddsAndDeleteRemoves() {
        InMemoryProject p = new InMemoryProject();
        ModelElement author = ModelElement.create(a, "Author");
        new CreateDeleteOperation(author, false).apply(p);
        assertTrue(p.contains(a));

        new CreateDeleteOperation(author, true).apply(p);
        assertFalse(p.contains(a));
    }

    @Test
    void singleReferenceOperationSetsTarget() {
        InMemoryProject p = projectWithBook();
        new SingleReferenceOperation(book, "writtenBy", null, a).apply(p);
        assertEquals(List.of(a), p.element(book).references("writtenBy"));
    }

    @Test
    void multiReferenceAddInsertsAtIndex() {
        InMemoryProject p = projectWithBook();
        p.element(book).references("authors").addAll(List.of(a, c));
        new MultiReferenceOperation(book, "authors", true, 1, List.of(b)).apply(p);
        assertEquals(List.of(a, b, c), p.element(book).references("authors"));
    }

    @Test
    void multiReferenceRemoveDeletesValues() {
        InMemoryProject p = projectWithBook();
        p.element(book).references("authors").addAll(List.of(a, b, c));
        new MultiReferenceOperation(book, "authors", false, 1, List.of(b)).apply(p);
        assertEquals(List.of(a, c), p.element(book).references("authors"));
    }

    @Test
    void moveReordersReference() {
        InMemoryProject p = projectWithBook();
        p.element(book).references("authors").addAll(List.of(a, b, c));
        new MReferenceMoveOperation(book, "authors", b, 1, 2).apply(p);
        assertEquals(List.of(a, c, b), p.element(book).references("authors"));
    }

    @Test
    void applyIsRobustWhenElementMissing() {
        InMemoryProject p = new InMemoryProject(); // no "book"
        // none of these must throw; all are zero-effect
        new AttributeOperation(book, "title", null, "X").apply(p);
        new SingleReferenceOperation(book, "writtenBy", null, a).apply(p);
        new MultiReferenceOperation(book, "authors", true, 0, List.of(a)).apply(p);
        new MReferenceMoveOperation(book, "authors", a, 0, 1).apply(p);
        assertFalse(p.contains(book));
    }

    @Test
    void compositeAppliesInOrder() {
        InMemoryProject p = projectWithBook();
        AbstractOperation composite = new CompositeOperation(List.of(
                new AttributeOperation(book, "title", null, "v1"),
                new AttributeOperation(book, "title", "v1", "v2")));
        composite.apply(p);
        assertEquals("v2", p.element(book).getAttribute("title"));
    }
}
