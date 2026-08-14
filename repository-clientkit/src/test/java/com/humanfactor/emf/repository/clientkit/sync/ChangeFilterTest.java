package com.humanfactor.emf.repository.clientkit.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link ChangeFilter} keeps a root when its label, its element name, or a descendant matches — matching against the
 * same text {@link ElementAwareOperationRenderer} renders. A fake resolver names every element "Employee &lt;id&gt;".
 */
class ChangeFilterTest {

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    private final NameResolver names = elementId -> elementId == null ? "?" : "Employee " + elementId.value();

    private final AbstractOperation created =
            new CreateDeleteOperation(List.of(ModelElement.create(id("e1"), "Employee")), false); // "Created Employee e1"
    private final AbstractOperation salary =
            new AttributeOperation(id("e2"), "salary", 100, 200); // "Set salary in Employee e2 from 100 to 200"
    private final AbstractOperation renamedInComposite =
            new CompositeOperation(List.of(new AttributeOperation(id("e3"), "name", "a", "b"))); // child: "Set name ..."

    private List<AbstractOperation> roots() {
        return List.of(created, salary, renamedInComposite);
    }

    private List<AbstractOperation> filter(String query) {
        return ChangeFilter.apply(roots(), query, names);
    }

    @Test
    void aBlankQueryKeepsEverything() {
        assertEquals(roots(), filter(""));
        assertEquals(roots(), filter("   "));
        assertEquals(roots(), filter(null));
    }

    @Test
    void matchesAgainstTheRenderedLabelCaseInsensitively() {
        assertEquals(List.of(salary), filter("SALARY"));
    }

    @Test
    void aDescendantMatchKeepsTheComposite() {
        assertEquals(List.of(renamedInComposite), filter("name"));
    }

    @Test
    void matchesTheElementNameThroughTheResolver() {
        // Every element resolves to "Employee <id>", so all three rows mention "employee".
        assertEquals(roots(), filter("employee"));
    }

    @Test
    void aNonMatchingQueryKeepsNothing() {
        assertEquals(List.of(), filter("zzz"));
    }
}
