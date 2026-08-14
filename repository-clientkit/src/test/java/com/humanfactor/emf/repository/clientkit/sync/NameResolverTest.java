package com.humanfactor.emf.repository.clientkit.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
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
}
