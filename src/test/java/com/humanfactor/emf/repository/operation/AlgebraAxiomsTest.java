package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Verifies the operation-algebra axioms (spec §4.2, §8):
 * reverse determinism {@code (o⁻¹)⁻¹ = o} and cancellation {@code (m + o) + o⁻¹ = m}.
 */
class AlgebraAxiomsTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId a = ModelElementId.fromString("a");
    private final ModelElementId b = ModelElementId.fromString("b");
    private final ModelElementId c = ModelElementId.fromString("c");

    /** A project holding a Book with an "authors" list [a, c] and title "v0". */
    private InMemoryProject baseProject() {
        InMemoryProject p = new InMemoryProject();
        ModelElement bookEl = ModelElement.create(book, "Book");
        bookEl.setAttribute("title", "v0");
        bookEl.references("authors").addAll(List.of(a, c));
        p.addElement(bookEl);
        return p;
    }

    private List<AbstractOperation> sampleOperations() {
        ModelElement author = ModelElement.create(a, "Author");
        return List.of(
                new AttributeOperation(book, "title", "v0", "v1"),
                new SingleReferenceOperation(book, "editor", null, a),
                new MultiReferenceOperation(book, "authors", true, 1, List.of(b)),
                new MultiReferenceOperation(book, "authors", false, 0, List.of(a)),
                new MReferenceMoveOperation(book, "authors", a, 0, 1),
                new CreateDeleteOperation(ModelElement.create(c, "Chapter"), false),
                new CompositeOperation(List.of(
                        new AttributeOperation(book, "title", "v0", "v1"),
                        new MultiReferenceOperation(book, "authors", true, 2, List.of(b)))));
    }

    @Test
    void reverseIsDeterministic() {
        for (AbstractOperation o : sampleOperations()) {
            assertEquals(o, o.reverse().reverse(),
                    "(o⁻¹)⁻¹ must equal o for " + o);
        }
    }

    @Test
    void applyThenReverseCancels() {
        for (AbstractOperation o : sampleOperations()) {
            InMemoryProject m = baseProject();
            InMemoryProject original = m.copy();
            o.apply(m);
            o.reverse().apply(m);
            assertEquals(original, m, "(m + o) + o⁻¹ must equal m for " + o);
        }
    }

    @Test
    void createThenDeleteLeavesProjectUnchanged() {
        InMemoryProject m = baseProject();
        InMemoryProject original = m.copy();
        AbstractOperation create = new CreateDeleteOperation(ModelElement.create(b, "Author"), false);
        create.apply(m);
        create.reverse().apply(m);
        assertEquals(original, m);
    }

    @Test
    void deleteThenCreateRestoresElementWithState() {
        InMemoryProject m = baseProject();
        InMemoryProject original = m.copy();
        // delete the existing Book (with its title + authors), then restore it
        AbstractOperation delete =
                new CreateDeleteOperation(m.element(book), true);
        delete.apply(m);
        delete.reverse().apply(m);
        assertEquals(original, m);
    }

    @Test
    void embeddedElementDoesNotAliasLiveState() {
        InMemoryProject m = baseProject();
        Supplier<Object> title = () -> m.element(book).getAttribute("title");
        CreateDeleteOperation delete = new CreateDeleteOperation(m.element(book), true);
        // mutating the live element after capture must not change the embedded copy
        m.element(book).setAttribute("title", "mutated");
        delete.apply(m);            // removes the book
        delete.reverse().apply(m);  // restores the embedded copy (title == "v0")
        assertEquals("v0", title.get());
    }
}
