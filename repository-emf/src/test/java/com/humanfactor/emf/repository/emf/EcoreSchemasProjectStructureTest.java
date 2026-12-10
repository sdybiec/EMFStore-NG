package com.humanfactor.emf.repository.emf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.validate.ConformanceSchema;

import java.util.List;
import java.util.Set;
import org.eclipse.emf.ecore.EAnnotation;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.ExtendedMetaData;
import org.junit.jupiter.api.Test;

/**
 * <b>The Ecore projection carries the structural facts commit validation checks</b> (design note
 * {@code metamodel-aware-merging.md}, step 1): containment, a cross-reference pair's opposite, uniqueness, and which
 * feature-map members hold a value at most once. Read from {@code EReference} and {@code ExtendedMetaData}, so a rule
 * about them is a rule about what the metamodel declares.
 */
class EcoreSchemasProjectStructureTest {

    private static final EcoreFactory F = EcoreFactory.eINSTANCE;

    @Test
    void referencesCarryContainmentOppositeAndUniqueness() {
        ConformanceSchema.SchemaClass person = project().classNamed("Person");
        ConformanceSchema.Feature left = feature(person, "left");
        assertEquals("right", left.opposite());
        assertFalse(left.containment());
        assertFalse(left.unique(), "a single reference is not a list, so uniqueness is not its rule");
        ConformanceSchema.Feature likes = feature(person, "likes");
        assertEquals("likedBy", likes.opposite());
        assertTrue(likes.unique());
        ConformanceSchema.Feature parts = feature(person, "parts");
        assertTrue(parts.containment());
        assertNull(parts.opposite(), "a containment's opposite is its container end, which the neutral model does not store");
        ConformanceSchema.Feature bag = feature(person, "bag");
        assertFalse(bag.unique(), "a reference declared non-unique stays unchecked");
    }

    @Test
    void aFeatureMapGroupNamesItsMembersThatHoldAValueOnce() {
        ConformanceSchema.Feature mixed = feature(project().classNamed("Person"), "mixed");
        assertEquals(ConformanceSchema.FeatureKind.FEATURE_MAP_GROUP, mixed.kind());
        assertEquals(Set.of("cite", "tag"), mixed.uniqueMembers(),
                "the reference member, and the attribute member declared unique; not the one declared non-unique");
    }

    private static ConformanceSchema.Feature feature(ConformanceSchema.SchemaClass declared, String name) {
        return declared.checkedFeatures().stream().filter(f -> f.name().equals(name)).findFirst().orElseThrow();
    }

    private static ConformanceSchema project() {
        EPackage pkg = F.createEPackage();
        pkg.setName("structure");
        pkg.setNsURI("http://example.org/structure");
        pkg.setNsPrefix("structure");
        EClass person = F.createEClass();
        person.setName("Person");
        pkg.getEClassifiers().add(person);
        EReference left = reference("left", person, 1);
        EReference right = reference("right", person, 1);
        left.setEOpposite(right);
        right.setEOpposite(left);
        EReference likes = reference("likes", person, -1);
        EReference likedBy = reference("likedBy", person, -1);
        likes.setEOpposite(likedBy);
        likedBy.setEOpposite(likes);
        EReference parts = reference("parts", person, -1);
        parts.setContainment(true);
        EReference bag = reference("bag", person, -1);
        bag.setUnique(false);
        EAttribute mixed = F.createEAttribute();
        mixed.setName("mixed");
        mixed.setEType(EcorePackage.Literals.EFEATURE_MAP_ENTRY);
        mixed.setUpperBound(-1);
        annotate(mixed, "kind", "group");
        EReference cite = member(reference("cite", person, -1));
        EAttribute tag = member(attribute("tag", true));
        EAttribute note = member(attribute("note", false));
        person.getEStructuralFeatures().addAll(List.of(left, right, likes, likedBy, parts, bag, mixed, cite, tag, note));
        return EcoreSchemas.of("structure", List.of(pkg));
    }

    private static EReference reference(String name, EClass type, int upper) {
        EReference r = F.createEReference();
        r.setName(name);
        r.setEType(type);
        r.setUpperBound(upper);
        return r;
    }

    private static EAttribute attribute(String name, boolean unique) {
        EAttribute a = F.createEAttribute();
        a.setName(name);
        a.setEType(EcorePackage.Literals.ESTRING);
        a.setUpperBound(-1);
        a.setUnique(unique);
        return a;
    }

    private static <T extends EStructuralFeature> T member(T feature) {
        feature.setVolatile(true);
        feature.setTransient(true);
        feature.setDerived(true);
        annotate(feature, "group", "#mixed");
        return feature;
    }

    private static void annotate(EStructuralFeature feature, String key, String value) {
        EAnnotation a = F.createEAnnotation();
        a.setSource(ExtendedMetaData.ANNOTATION_URI);
        a.getDetails().put(key, value);
        feature.getEAnnotations().add(a);
    }
}
