package com.humanfactor.emf.repository.clientkit.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MultiAttributeOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link ElementAwareOperationRenderer} turns operations into human sentences. A fake {@link NameResolver} wraps each
 * id in guillemets so the resolved position is visible in the assertions; the real resolution is pinned by
 * {@link NameResolverTest}.
 */
class ElementAwareOperationRendererTest {

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    private final NameResolver names = elementId -> elementId == null ? "?" : "«" + elementId.value() + "»";
    private final ElementAwareOperationRenderer renderer = new ElementAwareOperationRenderer(names);

    @Test
    void createAndDeleteNameTheElement() {
        ModelElement employee = ModelElement.create(id("e1"), "Employee");
        assertEquals("Created «e1»", renderer.label(new CreateDeleteOperation(List.of(employee), false)));
        assertEquals("Deleted «e1»", renderer.label(new CreateDeleteOperation(List.of(employee), true)));
    }

    @Test
    void settingAnAttributeReadsToOrFromTo() {
        assertEquals("Set name in «e1» to 'Jochen'",
                renderer.label(new AttributeOperation(id("e1"), "name", null, "Jochen")));
        assertEquals("Set name in «e1» from 'Thunderbird' to 'Thunderstorm'",
                renderer.label(new AttributeOperation(id("e1"), "name", "Thunderbird", "Thunderstorm")));
    }

    @Test
    void clearingAnAttributeReadsUnset() {
        assertEquals("Unset name in «e1»", renderer.label(new AttributeOperation(id("e1"), "name", "x", null)));
    }

    @Test
    void referencesResolveTheirTargets() {
        assertEquals("Unset advisor in «e1» from previous value «a»",
                renderer.label(new SingleReferenceOperation(id("e1"), "advisor", id("a"), null)));
        assertEquals("Set advisor in «e1» to «b»",
                renderer.label(new SingleReferenceOperation(id("e1"), "advisor", null, id("b"))));
    }

    @Test
    void manyValuedAddAndRemoveListTheValues() {
        assertEquals("Added «a», «b» to items in «e1»",
                renderer.label(new MultiReferenceOperation(id("e1"), "items", true, 0, List.of(id("a"), id("b")))));
        assertEquals("Removed «a» from items in «e1»",
                renderer.label(new MultiReferenceOperation(id("e1"), "items", false, 0, List.of(id("a")))));
        assertEquals("Added 'x' to tags in «e1»",
                renderer.label(new MultiAttributeOperation(id("e1"), "tags", true, 0, List.of("x"))));
    }

    @Test
    void aReorderReadsAsMove() {
        assertEquals("Moved a value in items of «e1»",
                renderer.label(new MReferenceMoveOperation(id("e1"), "items", id("v"), 2, 0)));
    }

    @Test
    void aCompositeSummarizesItsLeafCount() {
        AttributeOperation leaf = new AttributeOperation(id("e1"), "name", "a", "b");
        assertTrue(renderer.label(new CompositeOperation(List.of(leaf))).contains("1 change"));
    }
}
