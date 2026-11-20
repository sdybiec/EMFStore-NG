package com.humanfactor.emf.repository.clientkit.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureMapMoveOperation;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;
import com.humanfactor.emf.repository.operation.MAttributeMoveOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MapOperation;
import com.humanfactor.emf.repository.operation.MultiAttributeOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;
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

    /** It used to read "Moved a value in items of «e1»": which value, and from where to where, were both in hand. */
    @Test
    void aReorderNamesTheValueAndCountsPositionsFromOne() {
        assertEquals("Moved «v» in items of «e1» from position 3 to 1",
                renderer.label(new MReferenceMoveOperation(id("e1"), "items", id("v"), 2, 0)));
        assertEquals("Moved 'x' in tags of «e1» from position 1 to 2",
                renderer.label(new MAttributeMoveOperation(id("e1"), "tags", "x", 0, 1)));
        assertEquals("Moved «b» in books of «lib» from position 2 to 1",
                renderer.label(new FeatureMapMoveOperation(id("lib"), "books",
                        FeatureMapEntry.ref("borrowedBooks", id("b")), 1, 0)));
    }

    /** It used to fall back to "ReparentOperation on «c»'s id". */
    @Test
    void aReparentSaysFromWhereToWhere() {
        assertEquals("Moved «c» from items of «p1» to children of «p2»",
                renderer.label(new ReparentOperation(id("c"), id("p1"), "items", 0, id("p2"), "children", 2)));
        assertEquals("Moved «c» from borrowedBooks to returnedBooks of «p»",
                renderer.label(new ReparentOperation(id("c"), id("p"), "borrowedBooks", 0, id("p"), "returnedBooks", 0)));
    }

    /** It used to read "Added a value to books in «lib»": the member feature is what the editor shows the row under. */
    @Test
    void aFeatureMapEditNamesTheValueAndTheMemberFeature() {
        assertEquals("Added «b» to borrowedBooks in «lib»", renderer.label(new FeatureMapOperation(id("lib"), "books",
                true, 0, FeatureMapEntry.ref("borrowedBooks", id("b")))));
        assertEquals("Removed 'note' from comments in «lib»", renderer.label(new FeatureMapOperation(id("lib"),
                "mixed", false, 3, FeatureMapEntry.datatype("comments", "note"))));
    }

    /** It used to read "Changed properties in «e1»" for all three. */
    @Test
    void aMapEditNamesTheKeyAndTheValues() {
        assertEquals("Set 'colour' in properties of «e1» to 'red'", renderer.label(new MapOperation(id("e1"),
                "properties", "colour", null, MapValue.datatype("red"))));
        assertEquals("Changed 'colour' in properties of «e1» from 'red' to 'blue'", renderer.label(new MapOperation(
                id("e1"), "properties", "colour", MapValue.datatype("red"), MapValue.datatype("blue"))));
        assertEquals("Removed 'colour' from properties of «e1»", renderer.label(new MapOperation(id("e1"),
                "properties", "colour", MapValue.datatype("blue"), null)));
        assertEquals("Set «k» in owners of «e1» to «v»", renderer.label(new MapOperation(id("e1"), "owners", id("k"),
                null, MapValue.ref(id("v")))));
    }

    @Test
    void aSubtreeCreateCountsWhatCameWithIt() {
        ModelElement root = ModelElement.create(id("e1"), "Employee");
        assertEquals("Created «e1» and 2 more elements", renderer.label(new CreateDeleteOperation(
                List.of(root, ModelElement.create(id("e2"), "Note"), ModelElement.create(id("e3"), "Note")), false)));
        assertEquals("Deleted «e1» and 1 more element", renderer.label(new CreateDeleteOperation(
                List.of(root, ModelElement.create(id("e2"), "Note")), true)));
    }

    @Test
    void aLongAddNamesThreeValuesAndCountsTheRest() {
        assertEquals("Added «a», «b», «c» and 2 more to items in «e1»", renderer.label(new MultiReferenceOperation(
                id("e1"), "items", true, 0, List.of(id("a"), id("b"), id("c"), id("d"), id("e")))));
    }

    /**
     * A composite leads with its command's label and says its principal change: it used to read "2 changes to …" with
     * the label the recorder had kept from the EMF command thrown away.
     */
    @Test
    void aCompositeLeadsWithItsCommandLabelAndPrincipalChange() {
        AttributeOperation rename = new AttributeOperation(id("e1"), "name", "a", "b");
        MultiReferenceOperation unlink = new MultiReferenceOperation(id("lib"), "items", false, 0, List.of(id("e1")));
        CreateDeleteOperation delete = new CreateDeleteOperation(List.of(ModelElement.create(id("e1"), "Item")), true);

        assertEquals("Set name in «e1» from 'a' to 'b'", renderer.label(new CompositeOperation(List.of(rename))));
        assertEquals("Retire Book: Set name in «e1» from 'a' to 'b'",
                renderer.label(new CompositeOperation(List.of(rename), null, "Retire Book")));
        assertEquals("Delete: Deleted «e1» and 1 more change",
                renderer.label(new CompositeOperation(List.of(unlink, delete), null, "Delete")));
        assertEquals("Removed «e1» from items in «lib» and 2 more changes", renderer.label(new CompositeOperation(
                List.of(unlink, new CompositeOperation(List.of(rename, rename))))));
    }

    /** Feature names and datatype values go through the resolver, which is where a model's own labels come in. */
    @Test
    void featureNamesAndValuesAreTheResolversToGive() {
        NameResolver labelled = new NameResolver() {
            @Override public String nameOf(ModelElementId elementId) {
                return "«" + elementId.value() + "»";
            }

            @Override public String typeOf(ModelElementId elementId) {
                return "Book";
            }

            @Override public String featureName(String type, String feature) {
                return type + "." + feature + " shown";
            }

            @Override public String valueText(String type, String feature, Object value) {
                return value instanceof String ? null : "literal " + value;
            }
        };
        ElementAwareOperationRenderer withLabels = new ElementAwareOperationRenderer(labelled);

        assertEquals("Set Book.category shown in «b» to literal 2",
                withLabels.label(new AttributeOperation(id("b"), "category", null, 2)));
        assertEquals("Set Book.title shown in «b» to 'Dune'",
                withLabels.label(new AttributeOperation(id("b"), "title", null, "Dune")));
    }
}
