package com.humanfactor.emf.repository.clientkit.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import java.util.List;
import org.junit.jupiter.api.Test;

/** {@link NameResolver}: raw-id, project (type + name / fallbacks), and the captured-element overlay for deletes. */
class NameResolverTest {

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    private static InMemoryModelElement element(String id, String type, String name) {
        InMemoryModelElement e = new InMemoryModelElement(id(id), type);
        if (name != null) {
            e.setAttribute("name", name);
        }
        return e;
    }

    @Test
    void byIdReturnsTheRawId() {
        assertEquals("abc", NameResolver.byId().nameOf(id("abc")));
        assertEquals("?", NameResolver.byId().nameOf(null));
    }

    @Test
    void forProjectReturnsTypePlusName() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(element("e1", "Employee", "Jochen Krause"));
        assertEquals("Employee Jochen Krause", NameResolver.forProject(project).nameOf(id("e1")));
    }

    @Test
    void forProjectFallsBackToTypeAndShortIdWhenUnnamed() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(element("e1", "Employee", null));
        assertEquals("Employee e1", NameResolver.forProject(project).nameOf(id("e1")));
    }

    @Test
    void forProjectReturnsAShortIdForAnElementItDoesNotContain() {
        InMemoryProject project = new InMemoryProject();
        assertEquals("e1", NameResolver.forProject(project).nameOf(id("e1"))); // short id, unchanged when <= 12 chars
        assertEquals("01234567…",
                NameResolver.forProject(project).nameOf(id("0123456789abcdef")), "a long id is truncated to 8 chars");
    }

    @Test
    void withCapturedElementsResolvesADeletedElementByItsCapturedName() {
        // The invoice is gone from the (empty) project, but its state was captured in the delete op.
        List<AbstractOperation> ops = List.of(
                new CreateDeleteOperation(List.of(element("d1", "Invoice", "2013-456")), true));
        NameResolver resolver = NameResolver.withCapturedElements(NameResolver.byId(), ops);

        assertEquals("Invoice 2013-456", resolver.nameOf(id("d1")), "resolved from the captured element");
        assertEquals("other", resolver.nameOf(id("other")), "falls back to the base resolver");
    }

    @Test
    void withCapturedElementsReturnsTheBaseWhenThereAreNoCaptures() {
        NameResolver base = NameResolver.byId();
        assertEquals(base, NameResolver.withCapturedElements(base, List.of()));
    }

    @Test
    void typeOfResolvesTheElementTypeOrNull() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(element("e1", "Employee", "Jochen Krause"));
        NameResolver resolver = NameResolver.forProject(project);

        assertEquals("Employee", resolver.typeOf(id("e1")));
        assertNull(resolver.typeOf(id("missing")), "an unknown element has no type");
        assertNull(NameResolver.byId().typeOf(id("e1")), "the id-only resolver knows no types");
    }

    @Test
    void withCapturedElementsResolvesADeletedElementType() {
        List<AbstractOperation> ops = List.of(
                new CreateDeleteOperation(List.of(element("d1", "Invoice", "2013-456")), true));
        NameResolver resolver = NameResolver.withCapturedElements(NameResolver.byId(), ops);

        assertEquals("Invoice", resolver.typeOf(id("d1")), "the deleted element's type comes from the capture");
        assertNull(resolver.typeOf(id("other")), "and falls back to the base resolver otherwise");
    }

    // --- an installed labeller -------------------------------------------------------------------------------------

    /** A labeller that answers only for Books, the way an item provider labels by a class's own label feature. */
    private static final class BooksOnly implements ElementLabeller {
        @Override public String text(ModelElement element) {
            return "Book".equals(element.type()) ? "Book " + element.getAttribute("title") : null;
        }

        @Override public Object image(ModelElement element) {
            return "Book".equals(element.type()) ? "book.gif" : null;
        }

        @Override public String featureName(String type, String feature) {
            return "Book".equals(type) && "title".equals(feature) ? "Title" : null;
        }

        @Override public String valueText(String type, String feature, Object value) {
            return "category".equals(feature) ? "Mystery" : null;
        }
    }

    private static InMemoryModelElement book(String id, String title) {
        InMemoryModelElement e = new InMemoryModelElement(id(id), "Book");
        e.setAttribute("title", title);
        return e;
    }

    /**
     * Both factories ask the installed labeller and keep their own form for whatever it has no answer to. A Book has no
     * {@code name} attribute, so without the labeller it reads as a type and an id, which is how the Gutenberg library's
     * books read in the Commit dialog.
     */
    @Test
    void anInstalledLabellerNamesWhatItKnowsAndLeavesTheRest() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(book("b1", "Dune"));
        project.addElement(element("e1", "Employee", "Jochen Krause"));
        List<AbstractOperation> deleted = List.of(new CreateDeleteOperation(List.of(book("d1", "Emma")), true));

        assertEquals("Book b1", NameResolver.forProject(project).nameOf(id("b1")), "the premise: no name attribute");
        ElementLabellers.install(new BooksOnly());
        try {
            NameResolver resolver = NameResolver.withCapturedElements(NameResolver.forProject(project), deleted);

            assertEquals("Book Dune", resolver.nameOf(id("b1")));
            assertEquals("Book Emma", resolver.nameOf(id("d1")), "a captured, deleted element is labelled too");
            assertEquals("Employee Jochen Krause", resolver.nameOf(id("e1")), "no answer keeps type and name");
            assertEquals("book.gif", resolver.imageOf(id("b1")));
            assertEquals("book.gif", resolver.imageOf(id("d1")));
            assertNull(resolver.imageOf(id("e1")));
            assertEquals("Title", resolver.featureName("Book", "title"));
            assertEquals("pages", resolver.featureName("Book", "pages"), "no answer keeps the feature's own name");
            assertEquals("Mystery", resolver.valueText("Book", "category", 0));
        } finally {
            ElementLabellers.install(null);
        }
    }

    /** A labeller that fails has no opinion: a label must never break a tree. */
    @Test
    void aLabellerThatThrowsIsIgnored() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(element("e1", "Employee", "Jochen Krause"));
        ElementLabellers.install(new ElementLabeller() {
            @Override public String text(ModelElement element) {
                throw new IllegalStateException("no item provider");
            }

            @Override public Object image(ModelElement element) {
                throw new IllegalStateException("no item provider");
            }

            @Override public String featureName(String type, String feature) {
                throw new IllegalStateException("no item provider");
            }

            @Override public String valueText(String type, String feature, Object value) {
                throw new IllegalStateException("no item provider");
            }
        });
        try {
            NameResolver resolver = NameResolver.forProject(project);

            assertEquals("Employee Jochen Krause", resolver.nameOf(id("e1")));
            assertNull(resolver.imageOf(id("e1")));
            assertEquals("name", resolver.featureName("Employee", "name"));
            assertNull(resolver.valueText("Employee", "name", "x"));
        } finally {
            ElementLabellers.install(null);
        }
    }
}
