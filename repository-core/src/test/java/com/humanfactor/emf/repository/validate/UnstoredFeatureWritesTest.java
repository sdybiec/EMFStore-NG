package com.humanfactor.emf.repository.validate;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Which writes {@link UnstoredFeatureWrites} reports, on a schema shaped like the Extended Library's: {@code name} is
 * stored on a {@code Library} and derived on a {@code Writer}, so the same name is refused or not by the class of the
 * element written, which is why the server needs types and cannot judge by name.
 */
class UnstoredFeatureWritesTest {

    private static final ModelElementId LIB = ModelElementId.fromString("lib");
    private static final ModelElementId W0 = ModelElementId.fromString("w0");
    private static final ModelElementId B0 = ModelElementId.fromString("b0");
    private static final Map<ModelElementId, String> TYPES = Map.of(LIB, "Library", W0, "Writer", B0, "Book");

    private static ConformanceSchema.Feature stored(String name, ConformanceSchema.FeatureKind kind) {
        return new ConformanceSchema.Feature(name, kind, 0, -1, true, "T", ConformanceSchema.ValueKind.UNCHECKED,
                List.of(), false, false, null);
    }

    private static final ConformanceSchema SCHEMA = new ConformanceSchema.Builder("extlib")
            .add(new ConformanceSchema.SchemaClass("Library", false, Set.of("Library"),
                    Set.of("name", "stock", "books", "people", "writers"),
                    List.of(stored("name", ConformanceSchema.FeatureKind.ATTRIBUTE),
                            stored("stock", ConformanceSchema.FeatureKind.REFERENCE),
                            stored("people", ConformanceSchema.FeatureKind.FEATURE_MAP_GROUP))))
            .add(new ConformanceSchema.SchemaClass("Writer", false, Set.of("Writer"),
                    Set.of("name", "firstName", "lastName"),
                    List.of(stored("firstName", ConformanceSchema.FeatureKind.ATTRIBUTE),
                            stored("lastName", ConformanceSchema.FeatureKind.ATTRIBUTE))))
            .build();

    private static List<String> report(AbstractOperation... ops) {
        return UnstoredFeatureWrites.in(SCHEMA, List.of(ops), TYPES::get).stream()
                .map(v -> v.elementId() + "." + v.feature())
                .toList();
    }

    @Test
    void theSameNameIsStoredOnOneClassAndDerivedOnAnother() {
        assertEquals(List.of(), report(new AttributeOperation(LIB, "name", "old", "new")));
        assertEquals(List.of("w0.name"), report(new AttributeOperation(W0, "name", "Isaac Asimov", "Ada Lovelace")));
    }

    @Test
    void aDerivedViewAndAMemberOutsideItsGroupAreRefusedAndTheGroupIsNot() {
        assertEquals(List.of("lib.books"), report(new MultiReferenceOperation(LIB, "books", false, 0, List.of(B0))));
        assertEquals(List.of("lib.writers"), report(new MultiReferenceOperation(LIB, "writers", true, 0, List.of(W0))));
        assertEquals(List.of(), report(new FeatureMapOperation(LIB, "people", true, 0, FeatureMapEntry.ref("writers", W0))));
    }

    @Test
    void aCreatedElementIsJudgedByWhatItCarriesAndByItsOwnTypeAfterwards() {
        ModelElementId w1 = ModelElementId.fromString("w1");
        ModelElement carrying = ModelElement.create(w1, "Writer");
        carrying.setAttribute("name", "Ursula Le Guin");
        assertEquals(List.of("w1.name"), report(new CreateDeleteOperation(carrying, false)));
        assertEquals(List.of("w1.name"), report(
                new CreateDeleteOperation(ModelElement.create(w1, "Writer"), false),
                new AttributeOperation(w1, "name", null, "Ursula Le Guin")));
    }

    @Test
    void aMoveIsJudgedAtBothEndsAndACompositeAllTheWayDown() {
        assertEquals(List.of("lib.writers"), report(new ReparentOperation(W0, LIB, "people", 0, LIB, "writers", 0)));
        assertEquals(List.of("lib.writers"), report(new ReparentOperation(W0, LIB, "writers", 0, LIB, "people", 0)));
        assertEquals(List.of("w0.name"), report(new CompositeOperation(List.of(
                new AttributeOperation(W0, "firstName", "Isaac", "Ada"),
                new AttributeOperation(W0, "name", "Isaac Asimov", "Ada Lovelace")))));
    }

    @Test
    void anUnknownTypeOrClassOrNameIsLeftToTheOtherRules() {
        ModelElementId stranger = ModelElementId.fromString("nobody");
        assertEquals(List.of(), report(new AttributeOperation(stranger, "name", null, "x")));
        assertEquals(List.of(), report(new AttributeOperation(B0, "name", null, "x"))); // Book is not in the schema
        assertEquals(List.of(), report(new AttributeOperation(W0, "nickname", null, "x"))); // undeclared-feature's
    }

    @Test
    void aDeleteCarriesStateItRemovesAndIsNotAWrite() {
        ModelElement leaving = ModelElement.create(W0, "Writer");
        leaving.setAttribute("name", "stale");
        assertEquals(List.of(), report(new CreateDeleteOperation(leaving, true)));
    }
}
