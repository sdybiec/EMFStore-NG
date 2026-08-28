package com.humanfactor.emf.repository.clientkit.emf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.RubricParser;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.impl.EcoreResourceFactoryImpl;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The converter, against the production metamodels that motivated it — two real {@code .ecore} files (103 classes,
 * 56 enums, 525 features) plus the external Texo package they inherit from.
 *
 * <p><b>The defect this class exists to prevent.</b> EMF's {@code EAttribute.isUnique()} defaults to {@code true};
 * a Rubric attribute defaults to {@code false} (a bag). A hand conversion of this very metamodel turned all eleven
 * of its many-valued attributes from sets into bags, because not one of them declares {@code unique} in the Ecore —
 * the flag is only ever written there on <em>single</em>-valued attributes, where it is inert. The result was
 * observable: two users adding the same value converge on one occurrence through the EMF binding and two through
 * the Rubric binding, from one metamodel. {@link #everyManyValuedAttributeCarriesItsUniquenessExplicitly} is the
 * permanent guard.
 */
class EcoreToRubricTest {

    /**
     * Loads all three metamodels into one {@link ResourceSet} so cross-document references resolve. Loading only the
     * one under test leaves every external supertype an unresolved proxy — which the converter now reports rather
     * than crashing on, but which would make this a test of the proxy path instead of the conversion.
     */
    private static EPackage load(String name) {
        ResourceSet rs = new ResourceSetImpl();
        rs.getResourceFactoryRegistry().getExtensionToFactoryMap().put("ecore", new EcoreResourceFactoryImpl());
        rs.getPackageRegistry().put(EcorePackage.eNS_URI, EcorePackage.eINSTANCE);
        EPackage wanted = null;
        for (String each : List.of("identifiable", "reportdesigner", "regatta")) {
            Resource r = rs.getResource(URI.createURI(
                    EcoreToRubricTest.class.getResource("/ecore/" + PROJECTS.get(each) + "/model/" + each
                            + ".ecore").toString()), true);
            EPackage pkg = (EPackage) r.getContents().get(0);
            rs.getPackageRegistry().put(pkg.getNsURI(), pkg);
            if (each.equals(name)) {
                wanted = pkg;
            }
        }
        EcoreUtil.resolveAll(rs);
        return wanted;
    }

    /**
     * The workspace layout the metamodels were authored in — they reference each other by <em>relative path</em>
     * ({@code ../../com.humanfactor.emf.identifiable.entity/model/identifiable.ecore}), not by nsURI, so the
     * fixtures have to sit in that shape or EMF leaves every external supertype an unresolved proxy.
     */
    private static final Map<String, String> PROJECTS = Map.of(
            "identifiable", "com.humanfactor.emf.identifiable.entity",
            "reportdesigner", "regatta",   // a sibling of regatta.ecore — it is referenced as "reportdesigner.ecore"
            "regatta", "regatta");

    private static final Map<String, String> REGATTA_IMPORTS = Map.of(
            "identifiable", "http://www.eclipse.org/emf/texo/test/model/base/identifiable",
            "reportdesigner", "http://www.rowtown.org/ReportDesign/1.0.1");

    private static EcoreToRubric.Result regatta() {
        return EcoreToRubric.convert(load("regatta"), REGATTA_IMPORTS);
    }

    // ---- the whole point: unique --------------------------------------------------------------------------------

    @Test void everyManyValuedAttributeCarriesItsUniquenessExplicitly() {
        Rubric rubric = RubricParser.parse(regatta().json());
        List<Rubric.Attribute> manyValued = rubric.classes().values().stream()
                .flatMap(c -> c.features().values().stream())
                .filter(f -> f instanceof Rubric.Attribute)
                .map(f -> (Rubric.Attribute) f)
                .filter(Rubric.Attribute::many)
                .toList();

        assertEquals(11, manyValued.size(), "the metamodel's many-valued attributes");
        assertTrue(manyValued.stream().allMatch(Rubric.Attribute::unique),
                () -> "EMF defaults isUnique() to true and none of these declares otherwise, so every one is a SET. "
                        + "Rubric defaults to a bag, so the converter must say unique:true explicitly — omitting it "
                        + "silently changes merge behaviour. Bags found: "
                        + manyValued.stream().filter(a -> !a.unique()).map(Rubric.Attribute::name).toList());
    }

    @Test void aNonUniqueAttributeIsStillEmittedAsABag() {
        // The inversion must not become a blanket "always true": an Ecore that says unique="false" on a many-valued
        // attribute means a bag, and that has to survive too. Nothing in the production metamodels exercises this,
        // which is exactly why it is asserted here rather than assumed.
        EPackage pkg = EcoreFixtures.packageWithManyValuedAttributes();
        Rubric rubric = RubricParser.parse(EcoreToRubric.convert(pkg).json());
        Map<String, Rubric.Feature> features = rubric.classes().get("Thing").features();
        assertTrue(((Rubric.Attribute) features.get("labels")).unique(), "declares nothing → EMF's default, a set");
        assertFalse(((Rubric.Attribute) features.get("tags")).unique(), "declares unique=false → a bag");
    }

    @Test void aSingleValuedAttributeDoesNotCarryUniqueness() {
        String json = regatta().json();
        Rubric rubric = RubricParser.parse(json);
        boolean anySingleValuedUnique = rubric.classes().values().stream()
                .flatMap(c -> c.features().values().stream())
                .filter(f -> f instanceof Rubric.Attribute a && !a.many())
                .anyMatch(f -> ((Rubric.Attribute) f).unique());
        assertFalse(anySingleValuedUnique,
                "uniqueness is inert on a single-valued feature in both systems; the Ecore's 59 such declarations "
                        + "are serialization noise and must not be propagated");
    }

    // ---- what it produces ---------------------------------------------------------------------------------------

    @Test void theOutputParsesAsARubric() {
        Rubric rubric = RubricParser.parse(regatta().json());
        assertEquals("http://www.rowtown.org/RML/1.4.0", rubric.id());
        assertEquals(71, rubric.classes().size());
        assertEquals(47, rubric.enums().size());
        assertEquals(5, rubric.datatypes().size());
    }

    @Test void externalSupertypesGoThroughImportsAndQualifiedNames() {
        Rubric rubric = RubricParser.parse(regatta().json());
        long qualified = rubric.classes().values().stream()
                .flatMap(c -> c.superTypes().stream())
                .filter(s -> s.contains(":"))
                .count();
        assertEquals(44, qualified, "external supertype uses carried by imports + qualified names: 38 to "
                + "identifiable:IdentifiableInterface and 6 to reportdesigner");
        assertTrue(rubric.imports().containsKey("identifiable"));
    }

    @Test void eKeysBecomeADeclarativeConflictPolicy() {
        Rubric rubric = RubricParser.parse(regatta().json());
        long keyed = rubric.classes().values().stream()
                .flatMap(c -> c.features().values().stream())
                .filter(f -> f.conflict() != null && f.conflict().startsWith("keyed:"))
                .count();
        assertEquals(6, keyed, "eKeys is a list-lookup hint in Ecore; in Rubric it is a merge policy the runtime acts on");
    }

    @Test void transientAndReadOnlyAreCarried() {
        Rubric rubric = RubricParser.parse(regatta().json());
        long transientCount = rubric.classes().values().stream()
                .flatMap(c -> c.features().values().stream())
                .filter(f -> f instanceof Rubric.Attribute a ? a.isTransient()
                        : f instanceof Rubric.Reference r && r.isTransient())
                .count();
        long readOnlyCount = rubric.classes().values().stream()
                .flatMap(c -> c.features().values().stream())
                .filter(f -> f instanceof Rubric.Attribute a ? a.readOnly()
                        : f instanceof Rubric.Reference r && r.readOnly())
                .count();
        assertEquals(17, transientCount,
                "20 features are transient in the source, but three of them are also derived/volatile and the whole "
                        + "feature drops out before transient is ever considered");
        assertEquals(0, readOnlyCount,
                "This metamodel gives NO evidence for readOnly. Its three changeable=false features are the very "
                        + "same three that are derived/volatile, so the feature is dropped entirely and never "
                        + "reaches the readOnly flag. Recorded as a measurement, not a gap: readOnly is exercised "
                        + "by RubricTransientReadOnlyEnumTest against the seam it guards.");
    }

    @Test void anEnumLiteralWithADistinctWireSpellingKeepsIt() {
        Rubric rubric = RubricParser.parse(regatta().json());
        Rubric.EnumType withSpellings = rubric.enums().values().stream()
                .filter(e -> !e.lexical().isEmpty())
                .findFirst()
                .orElse(null);
        assertNotNull(withSpellings, "the metamodel has 31 literals whose serialized spelling differs from the name");
        String literal = withSpellings.lexical().keySet().iterator().next();
        assertEquals(literal, withSpellings.nameOf(withSpellings.lexical().get(literal)),
                "a document written in the wire spelling resolves back to the literal");
    }

    // ---- the fidelity report ------------------------------------------------------------------------------------

    @Test void theReportNamesEveryConstructItCouldNotCarry() {
        EcoreToRubric.Report report = regatta().report();
        assertEquals(525 - 96, report.features(), "regatta's own feature count (the pair totals 525)");
        assertTrue(report.droppedFeatures() > 0, "derived/volatile features drop out");

        List<String> constructs = report.dropped().stream().map(EcoreToRubric.Dropped::construct).distinct().toList();
        assertTrue(constructs.contains("EOperation"), constructs.toString());
        assertTrue(constructs.contains("EAnnotation"), constructs.toString());
        assertTrue(constructs.contains("unsettable"), constructs.toString());
        assertTrue(constructs.contains("derived/volatile feature"), constructs.toString());

        String rendered = report.render();
        assertTrue(rendered.contains("features emitted"), rendered);
        assertTrue(rendered.contains("not carried:"), rendered);
        // Every dropped item names its site, so the reader can go and look at it.
        assertTrue(report.dropped().stream().allMatch(d -> !d.where().isBlank()));
    }

    @Test void aCleanMetamodelReportsNothingDropped() {
        EcoreToRubric.Report report = EcoreToRubric.convert(EcoreFixtures.packageWithManyValuedAttributes()).report();
        assertEquals(2, report.features());
        assertEquals(2, report.emittedFeatures());
        assertTrue(report.render().contains("nothing dropped"), report.render());
    }

    @Test void theTexoIdAnnotationIsReportedRatherThanSilentlyDropped() {
        // identifiable is small but not clean: IdentifiableInterface.dbId carries a Texo id=true annotation. Rubric
        // could hold that as a class-level `id`, and this converter does not — so the report has to say so, which is
        // the difference between a known gap and a silent loss.
        EcoreToRubric.Report report = EcoreToRubric.convert(load("identifiable")).report();
        assertEquals(4, report.features());
        assertEquals(4, report.emittedFeatures());
        assertTrue(report.dropped().stream().anyMatch(d -> d.construct().equals("EAnnotation")),
                () -> "expected the Texo annotation to be reported: " + report.render());
    }

    @Test void theSecondProductionMetamodelConvertsToo() {
        EcoreToRubric.Result result = EcoreToRubric.convert(load("reportdesigner"),
                Map.of("identifiable", "http://www.eclipse.org/emf/texo/test/model/base/identifiable"));
        Rubric rubric = RubricParser.parse(result.json());
        assertEquals(32, rubric.classes().size());
        assertEquals(9, rubric.enums().size());
        assertEquals(96, result.report().features());
    }
}
