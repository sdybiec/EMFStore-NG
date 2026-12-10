package com.humanfactor.emf.repository.validate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * <b>The structural rules commit validation checks</b>, added on 2026-12-10 as step 1 of the design note
 * {@code metamodel-aware-merging.md}: whole opposite pairs, unique references and feature-map members, a single container,
 * and no map or feature-map edge to an absent element.
 *
 * <p>Each rule is checked both ways the server asks: of a whole project, and incrementally of the elements a change
 * package could have broken. The incremental case that matters most is the half pair whose stale end sits on an element
 * the package never touched — the partner a set took its target from — which the scope reaches only because a reference
 * edit's old value is now in it. And a schema projected before these facts existed must find none of these violations:
 * absent means unknown, never false.
 */
class StructuralConformanceRulesTest {

    private static final LogMessage LOG = new LogMessage("test", Instant.EPOCH, "change");

    // ---- the schema: a Person with a single-with-single pair, a unique list, containment, a feature map and a map ----

    private static ConformanceSchema schema(boolean structural) {
        List<ConformanceSchema.Feature> features = List.of(
                reference("left", 1, structural, false, "right", false),
                reference("right", 1, structural, false, "left", false),
                reference("refs", -1, structural, false, null, true),
                reference("parts", -1, structural, true, null, false),
                new ConformanceSchema.Feature("mixed", ConformanceSchema.FeatureKind.FEATURE_MAP_GROUP, 0, -1, true,
                        "EFeatureMapEntry", ConformanceSchema.ValueKind.UNCHECKED, List.of(), false, false, null,
                        false, null, false, structural ? Set.of("cite") : Set.of()),
                new ConformanceSchema.Feature("links", ConformanceSchema.FeatureKind.MAP_GROUP, 0, -1, true,
                        "Link", ConformanceSchema.ValueKind.UNCHECKED, List.of(), false, false, null));
        ConformanceSchema.SchemaClass person = new ConformanceSchema.SchemaClass("Person", false, Set.of("Person"),
                Set.of("left", "right", "refs", "parts", "mixed", "links", "cite", "note"), features);
        return new ConformanceSchema.Builder("test").add(person).build();
    }

    private static ConformanceSchema.Feature reference(String name, int upper, boolean structural, boolean containment,
                                                       String opposite, boolean unique) {
        if (!structural) {
            return new ConformanceSchema.Feature(name, ConformanceSchema.FeatureKind.REFERENCE, 0, upper, upper != 1,
                    "Person", ConformanceSchema.ValueKind.UNCHECKED, List.of(), false, false, "Person");
        }
        return new ConformanceSchema.Feature(name, ConformanceSchema.FeatureKind.REFERENCE, 0, upper, upper != 1,
                "Person", ConformanceSchema.ValueKind.UNCHECKED, List.of(), false, false, "Person",
                containment, opposite, unique, Set.of());
    }

    private static InMemoryProject people(int n) {
        InMemoryProject p = new InMemoryProject();
        for (int i = 0; i < n; i++) {
            p.addElement(ModelElement.create(id("p" + i), "Person"));
        }
        return p;
    }

    // ---- opposites ------------------------------------------------------------------------------------------------

    @Test
    void aHalfPairIsReported() {
        InMemoryProject p = people(3);
        p.element(id("p0")).references("left").add(id("p1"));   // p1.right is not p0
        assertEquals(List.of("half-pair"), codes(validator(true).validate(p)));
    }

    @Test
    void theStaleEndOnAnElementThePackageNeverTouchedIsFoundThroughTheOldValue() {
        // Head held p4.left = p3 and p3.right = p4; a package rewrites p3.right to p0 and p0.left to p3, and does not
        // release p4. Only p3 and p0 are touched; p4 is named as the old value of p3.right.
        InMemoryProject p = people(5);
        p.element(id("p3")).references("right").add(id("p0"));
        p.element(id("p0")).references("left").add(id("p3"));
        p.element(id("p4")).references("left").add(id("p3"));
        ChangePackage change = change(
                new SingleReferenceOperation(id("p3"), "right", true, "left", id("p4"), id("p0")),
                new SingleReferenceOperation(id("p0"), "left", true, "right", null, id("p3")));
        List<Violation> found = validator(true).validate(p, change);
        assertEquals(List.of("half-pair"), codes(found));
        assertEquals("p4", found.get(0).elementId());
    }

    @Test
    void wholePairsAreClean() {
        InMemoryProject p = people(2);
        p.element(id("p0")).references("left").add(id("p1"));
        p.element(id("p1")).references("right").add(id("p0"));
        assertEquals(List.of(), validator(true).validate(p));
    }

    // ---- uniqueness -----------------------------------------------------------------------------------------------

    @Test
    void aUniqueListNamingATargetTwiceIsReported() {
        InMemoryProject p = people(2);
        p.element(id("p0")).references("refs").addAll(List.of(id("p1"), id("p1")));
        assertEquals(List.of("duplicate-reference"), codes(validator(true).validate(p)));
    }

    @Test
    void aUniqueFeatureMapMemberHoldingAValueTwiceIsReportedAndABagMemberIsNot() {
        InMemoryProject p = people(2);
        List<FeatureMapEntry> mixed = p.element(id("p0")).featureMap("mixed");
        mixed.add(FeatureMapEntry.ref("cite", id("p1")));
        mixed.add(FeatureMapEntry.ref("cite", id("p1")));
        mixed.add(new FeatureMapEntry("note", MapValue.datatype("x")));
        mixed.add(new FeatureMapEntry("note", MapValue.datatype("x")));
        assertEquals(List.of("duplicate-feature-map-entry"), codes(validator(true).validate(p)));
    }

    // ---- edges to absent elements ----------------------------------------------------------------------------------

    @Test
    void featureMapEntriesAndMapKeysAndValuesNamingAnAbsentElementAreReported() {
        InMemoryProject p = people(1);
        p.element(id("p0")).featureMap("mixed").add(FeatureMapEntry.ref("cite", id("gone")));
        p.element(id("p0")).mapValues("links").put("k", MapValue.ref(id("gone")));
        p.element(id("p0")).mapValues("links").put(id("gone2"), MapValue.datatype("v"));
        assertEquals(List.of("dangling-reference", "dangling-reference", "dangling-reference"),
                codes(validator(true).validate(p)));
    }

    @Test
    void incrementallyADeleteRechecksWhatNamedItThroughAMapOrAFeatureMap() {
        // The commit touches only p2, by deleting it. Its referrers are re-checked because they name it, and two of
        // the three name it through structures a plain-reference scan never reads.
        InMemoryProject p = people(3);
        p.element(id("p0")).featureMap("mixed").add(FeatureMapEntry.ref("cite", id("p2")));
        p.element(id("p1")).mapValues("links").put("k", MapValue.ref(id("p2")));
        p.element(id("p1")).mapValues("links").put(id("p2"), MapValue.datatype("v"));
        ModelElement deleted = p.element(id("p2"));
        p.removeElement(id("p2"));
        ChangePackage delete = change(new CreateDeleteOperation(deleted, true));
        assertEquals(List.of("dangling-reference", "dangling-reference", "dangling-reference"),
                codes(validator(true).validate(p, delete)));
    }

    // ---- containment ----------------------------------------------------------------------------------------------

    @Test
    void anElementInTwoContainersIsReported() {
        InMemoryProject p = people(3);
        p.element(id("p0")).references("parts").add(id("p2"));
        p.element(id("p1")).references("parts").add(id("p2"));
        assertEquals(List.of("multiple-containers"), codes(validator(true).validate(p)));
    }

    @Test
    void incrementallyTheContainerScanRunsOnlyForAChangeThatEditsContainment() {
        InMemoryProject p = people(3);
        p.element(id("p0")).references("parts").add(id("p2"));
        p.element(id("p1")).references("parts").add(id("p2"));
        ChangePackage containment = change(
                new MultiReferenceOperation(id("p1"), "parts", true, 0, List.of(id("p2"))));
        assertEquals(List.of("multiple-containers"), codes(validator(true).validate(p, containment)));
        ChangePackage unrelated = change(
                new MultiReferenceOperation(id("p1"), "refs", true, 0, List.of(id("p0"))));
        assertEquals(List.of(), codes(validator(true).validate(p, unrelated)),
                "a change that edits no containment is not charged the scan, and is judged on a conformant base");
    }

    // ---- absent means unknown ---------------------------------------------------------------------------------------

    @Test
    void aSchemaWithoutTheStructuralFactsFindsNoneOfTheseViolations() {
        InMemoryProject p = people(3);
        p.element(id("p0")).references("left").add(id("p1"));
        p.element(id("p0")).references("refs").addAll(List.of(id("p1"), id("p1")));
        p.element(id("p0")).references("parts").add(id("p2"));
        p.element(id("p1")).references("parts").add(id("p2"));
        p.element(id("p0")).featureMap("mixed").addAll(List.of(FeatureMapEntry.ref("cite", id("p1")),
                FeatureMapEntry.ref("cite", id("p1"))));
        List<String> found = codes(validator(false).validate(p));
        assertFalse(found.contains("half-pair") || found.contains("duplicate-reference")
                || found.contains("multiple-containers") || found.contains("duplicate-feature-map-entry"), "" + found);
    }

    @Test
    void theCodecCarriesTheFactsAndWritesNothingNewForASchemaWithoutThem() {
        ConformanceSchema structural = schema(true);
        ConformanceSchema back = ConformanceSchemaCodec.decode(ConformanceSchemaCodec.encode(structural));
        assertEquals(structural.classNamed("Person").checkedFeatures(), back.classNamed("Person").checkedFeatures());

        String plain = ConformanceSchemaCodec.encode(schema(false));
        for (String key : List.of("\"cn\"", "\"op\"", "\"uq\"", "\"um\"")) {
            assertFalse(plain.contains(key), "an older schema's encoding gained " + key + ": " + plain);
        }
        assertTrue(ConformanceSchemaCodec.encode(structural).contains("\"op\""));
    }

    // ---- harness ----------------------------------------------------------------------------------------------------

    private static SchemaModelValidator validator(boolean structural) {
        return new SchemaModelValidator(schema(structural));
    }

    private static ChangePackage change(AbstractOperation... ops) {
        return new ChangePackage(List.of(ops), LOG);
    }

    private static List<String> codes(List<Violation> violations) {
        return violations.stream().map(Violation::code).sorted().toList();
    }

    private static ModelElementId id(String value) {
        return ModelElementId.fromString(value);
    }
}
