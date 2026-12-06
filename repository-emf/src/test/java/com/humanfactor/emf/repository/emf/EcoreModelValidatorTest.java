package com.humanfactor.emf.repository.emf;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.validate.ConformanceSchema;
import com.humanfactor.emf.repository.validate.Violation;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EEnumLiteral;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the Ecore conformance validator reports, and — more carefully — <b>what it deliberately does not</b>.
 *
 * <p>The checks it makes are the easy half to test. The half that decides whether governance is usable is the
 * false positives, because this validator's verdict can refuse a commit: a validator that reports a violation
 * EMF would not turns a legal write into a rejected one, and on Sonoteca's metamodel there are 231 features with
 * {@code lowerBound="1"} whose types have defaults. Those cases are the ones below with "not reported" in the
 * name, and each states why rather than merely asserting it.
 */
class EcoreModelValidatorTest {

    private static final LogMessage LOG = new LogMessage("tester", Instant.EPOCH, "validating");

    // ---- the metamodel under test ---------------------------------------------------------------------------

    private static EPackage library() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EcorePackage e = EcorePackage.eINSTANCE;

        EPackage pkg = f.createEPackage();
        pkg.setName("lib");
        pkg.setNsURI("http://example.com/lib");
        pkg.setNsPrefix("lib");

        EEnum category = f.createEEnum();
        category.setName("Category");
        for (String name : List.of("Mystery", "Biography")) {
            EEnumLiteral literal = f.createEEnumLiteral();
            literal.setName(name);
            literal.setValue(category.getELiterals().size());
            category.getELiterals().add(literal);
        }
        pkg.getEClassifiers().add(category);

        EClass agent = f.createEClass();
        agent.setName("Agent");
        agent.setAbstract(true);
        pkg.getEClassifiers().add(agent);

        EClass writer = f.createEClass();
        writer.setName("Writer");
        writer.getESuperTypes().add(agent);
        writer.getEStructuralFeatures().add(attribute(f, "name", e.getEString(), 0, 1, false));
        pkg.getEClassifiers().add(writer);

        EClass book = f.createEClass();
        book.setName("Book");
        book.getEStructuralFeatures().add(attribute(f, "title", e.getEString(), 1, 1, false));
        book.getEStructuralFeatures().add(attribute(f, "pages", e.getEInt(), 1, 1, false));
        book.getEStructuralFeatures().add(attribute(f, "isbn", e.getEString(), 1, 1, true)); // unsettable
        book.getEStructuralFeatures().add(attribute(f, "category", category, 0, 1, false));
        book.getEStructuralFeatures().add(attribute(f, "tags", e.getEString(), 0, 2, false));
        EReference author = f.createEReference();
        author.setName("author");
        author.setEType(writer);
        author.setLowerBound(1);
        author.setUpperBound(1);
        book.getEStructuralFeatures().add(author);
        EReference editor = f.createEReference();
        editor.setName("editor");
        editor.setEType(book); // deliberately wrong-typed target in one case below
        editor.setLowerBound(0);
        editor.setUpperBound(1);
        book.getEStructuralFeatures().add(editor);
        pkg.getEClassifiers().add(book);

        return pkg;
    }

    private static EAttribute attribute(EcoreFactory f, String name, org.eclipse.emf.ecore.EClassifier type,
                                        int lower, int upper, boolean unsettable) {
        EAttribute a = f.createEAttribute();
        a.setName(name);
        a.setEType(type);
        a.setLowerBound(lower);
        a.setUpperBound(upper);
        a.setUnsettable(unsettable);
        return a;
    }

    private static EcoreModelValidator validator() {
        return new EcoreModelValidator("http://example.com/lib", List.of(library()));
    }

    // ---- fixtures -------------------------------------------------------------------------------------------

    private static ModelElement writer(String id) {
        ModelElement w = ModelElement.create(ModelElementId.fromString(id), "Writer");
        w.setAttribute("name", "Asimov");
        return w;
    }

    /** A conformant Book: every required feature set, in the storable form the mapper would have used. */
    private static ModelElement book(String id, String authorId) {
        ModelElement b = ModelElement.create(ModelElementId.fromString(id), "Book");
        b.setAttribute("title", "Foundation");
        b.setAttribute("pages", 255);
        b.setAttribute("isbn", "0-00-000000-0");
        b.setAttribute("category", "Biography");
        b.references("author").add(ModelElementId.fromString(authorId));
        return b;
    }

    private static Project conformant() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(writer("w1"));
        p.addElement(book("b1", "w1"));
        return p;
    }

    private static List<String> codes(List<Violation> violations) {
        return violations.stream().map(Violation::code).sorted().toList();
    }

    // ---- the baseline ---------------------------------------------------------------------------------------

    @Test
    void aConformantModelProducesNothing() {
        assertEquals(List.of(), validator().validate(conformant()));
    }

    /**
     * A project's reserved settings model (docs/design/reserved-settings-model.md) is no domain metamodel's to
     * describe: its {@code ProjectSettings} and {@code FeatureRule} types are in no domain schema, so validating
     * them against one would flag every governed project that adopted settings, and under REJECT refuse its
     * commits. The server checks them at commit against their own invariants instead. Both validation paths are
     * asserted, because the incremental one decides what to skip separately.
     */
    @Test
    void theProjectsSettingsAreNotValidatedAgainstTheDomainSchema() {
        InMemoryProject p = (InMemoryProject) conformant();
        AbstractOperation rule = com.humanfactor.emf.repository.model.settings.SettingsEdits
                .addRule(p, "books", null, "isbn", null);
        rule.apply(p);

        assertEquals(List.of(), validator().validate(p));
        assertEquals(List.of(), validator().validate(p, new ChangePackage(List.of(rule), LOG)));
    }

    // ---- what it reports ------------------------------------------------------------------------------------

    @Test
    void anUnknownTypeIsReportedAndTheElementIsNotCheckedFurther() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(ModelElementId.fromString("x"), "Periodical"));

        List<Violation> found = validator().validate(p);

        assertEquals(List.of("unknown-type"), codes(found),
                "one violation, not also every required feature of a class that does not exist");
        assertTrue(found.get(0).message().contains("Periodical"), found.toString());
    }

    @Test
    void anAbstractTypeIsReported() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(ModelElementId.fromString("a"), "Agent"));

        assertEquals(List.of("abstract-type"), codes(validator().validate(p)));
    }

    @Test
    void aFeatureTheClassDoesNotDeclareIsReported() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(writer("w1"));
        ModelElement b = book("b1", "w1");
        b.setAttribute("publisher", "Gnome Press");
        p.addElement(b);

        List<Violation> found = validator().validate(p);

        assertEquals(List.of("undeclared-feature"), codes(found));
        assertEquals("publisher", found.get(0).feature());
    }

    @Test
    void aValueOutsideTheEnumIsReportedAsMembershipNotAsAType() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(writer("w1"));
        ModelElement b = book("b1", "w1");
        b.setAttribute("category", "Cookery");
        p.addElement(b);

        List<Violation> found = validator().validate(p);

        assertEquals(List.of("enum-membership"), codes(found));
        assertTrue(found.get(0).message().contains("Mystery"), "the message names the literals: " + found);
    }

    @Test
    void aWrongJavaTypeForAScalarIsReported() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(writer("w1"));
        ModelElement b = book("b1", "w1");
        b.setAttribute("pages", "lots");
        p.addElement(b);

        List<Violation> found = validator().validate(p);

        assertEquals(List.of("type-mismatch"), codes(found));
        assertEquals("pages", found.get(0).feature());
    }

    @Test
    void aReferenceToSomethingAbsentIsDangling() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(book("b1", "ghost"));

        List<Violation> found = validator().validate(p);

        assertEquals(List.of("dangling-reference"), codes(found));
        assertTrue(found.get(0).message().contains("ghost"), found.toString());
    }

    @Test
    void aReferenceToTheWrongClassIsReported() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(writer("w1"));
        ModelElement b = book("b1", "w1");
        b.references("author").clear();
        b.references("author").add(ModelElementId.fromString("b2")); // a Book, not a Writer
        p.addElement(b);
        p.addElement(book("b2", "w1"));

        List<Violation> found = validator().validate(p);

        assertEquals(List.of("type-mismatch"), codes(found));
        assertTrue(found.get(0).message().contains("Writer"), found.toString());
    }

    @Test
    void aSubclassSatisfiesAReferenceToItsSupertype() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage pkg = library();
        EReference agentRef = f.createEReference();
        agentRef.setName("agent");
        agentRef.setEType(pkg.getEClassifier("Agent"));
        agentRef.setUpperBound(1);
        ((EClass) pkg.getEClassifier("Book")).getEStructuralFeatures().add(agentRef);

        InMemoryProject p = new InMemoryProject();
        p.addElement(writer("w1"));
        ModelElement b = book("b1", "w1");
        b.references("agent").add(ModelElementId.fromString("w1")); // Writer is an Agent
        p.addElement(b);

        assertEquals(List.of(),
                new EcoreModelValidator("http://example.com/lib", List.of(pkg)).validate(p),
                "isSuperTypeOf, not equality — a reference accepts any subclass of its declared type");
    }

    @Test
    void tooManyValuesForAnUpperBoundIsReported() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(writer("w1"));
        ModelElement b = book("b1", "w1");
        b.attributeValues("tags").addAll(List.of("sf", "classic", "series"));
        p.addElement(b);

        List<Violation> found = validator().validate(p);

        assertEquals(List.of("multiplicity"), codes(found));
        assertTrue(found.get(0).message().contains("upper bound is 2"), found.toString());
    }

    @Test
    void aMissingRequiredReferenceIsReported() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(writer("w1"));
        ModelElement b = book("b1", "w1");
        b.references("author").clear();
        p.addElement(b);

        List<Violation> found = validator().validate(p);

        assertEquals(List.of("multiplicity"), codes(found));
        assertEquals("author", found.get(0).feature(),
                "a reference has no default value, so an unset required one is a violation EMF also reports");
    }

    @Test
    void aMissingRequiredAttributeWithNoDefaultIsReported() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(writer("w1"));
        ModelElement b = book("b1", "w1");
        b.setAttribute("title", null); // EString: getDefaultValue() is null, so EMF reports it too
        p.addElement(b);

        List<Violation> found = validator().validate(p);

        assertEquals(List.of("multiplicity"), codes(found));
        assertEquals("title", found.get(0).feature());
    }

    // ---- what it deliberately does not report --------------------------------------------------------------

    @Test
    void aMissingRequiredPrimitiveIsNotReportedBecauseEmfDoesNotReportItEither() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(writer("w1"));
        ModelElement b = book("b1", "w1");
        b.setAttribute("pages", null);
        p.addElement(b);

        assertEquals(List.of(), validator().validate(p),
                "EMF reports a required single-valued feature when eGet(f, false) is null, and an EInt never "
                        + "is -- it answers its default. Reporting this would refuse a commit EMF calls valid, "
                        + "and Sonoteca's metamodel has 231 lowerBound=1 primitives");
    }

    @Test
    void aMissingRequiredUnsettableAttributeIsNotReportedBecauseTheNeutralFormCannotTell() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(writer("w1"));
        ModelElement b = book("b1", "w1");
        b.setAttribute("isbn", null);
        p.addElement(b);

        assertEquals(List.of(), validator().validate(p),
                "ModelElement.setAttribute(f, null) REMOVES the key, so 'never set' and 'deliberately set to "
                        + "null' are one state here. EMF treats the first as a violation and the second as "
                        + "legal, and nothing in the neutral model can separate them, so this under-reports "
                        + "rather than refusing a legal write");
    }

    @Test
    void anElementOfTheReservedProjectStructureIsNotAnUnknownType() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(Structure.STRUCTURE_ROOT, "ProjectStructure"));
        ModelElement model = ModelElement.create(ModelElementId.fromString("m1"), "Model");
        model.references(Structure.CONTAINER).add(Structure.STRUCTURE_ROOT);
        p.addElement(model);
        p.addElement(writer("w1"));
        p.addElement(book("b1", "w1"));

        assertEquals(List.of(), validator().validate(p),
                "a project shared through the client kit carries Vellum's own structure nodes, which the "
                        + "DOMAIN metamodel does not declare -- reported naively that is one unknown-type per "
                        + "node on every commit");
    }

    @Test
    void aDomainClassCalledModelIsStillValidatedWhenItIsNotUnderTheStructureRoot() {
        EPackage pkg = library();
        EClass model = EcoreFactory.eINSTANCE.createEClass();
        model.setName("Model");
        model.getEStructuralFeatures().add(
                attribute(EcoreFactory.eINSTANCE, "label", EcorePackage.eINSTANCE.getEString(), 1, 1, false));
        pkg.getEClassifiers().add(model);

        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(Structure.STRUCTURE_ROOT, "ProjectStructure"));
        ModelElement reserved = ModelElement.create(ModelElementId.fromString("m1"), "Model");
        reserved.references(Structure.CONTAINER).add(Structure.STRUCTURE_ROOT);
        p.addElement(reserved);
        p.addElement(ModelElement.create(ModelElementId.fromString("m2"), "Model")); // a domain Model

        List<Violation> found = new EcoreModelValidator("http://example.com/lib", List.of(pkg)).validate(p);

        assertEquals(List.of("multiplicity"), codes(found),
                "reserved-ness is decided by the container chain, not by the type name -- exactly as "
                        + "EmfModelMapper.domainOnly decides it, and for the same reason");
        assertEquals("m2", found.get(0).elementId());
    }

    @Test
    void aTransientFeatureIsNotCheckedButIsStillDeclared() {
        // A transient feature is computed, so the mapper never persists one and the rules never walk it. It is
        // nevertheless a feature the class ANSWERS TO, and `undeclared-feature` is judged against the declared
        // set -- so narrowing that set to the checked features would turn a value stored under a transient name
        // into a violation on every commit, which is the false-positive direction governance cannot afford.
        EPackage pkg = library();
        EClass book = (EClass) pkg.getEClassifier("Book");
        EAttribute computed =
                attribute(EcoreFactory.eINSTANCE, "wordCount", EcorePackage.eINSTANCE.getEInt(), 0, 1, false);
        computed.setTransient(true);
        book.getEStructuralFeatures().add(computed);

        EcoreModelValidator validator = new EcoreModelValidator("http://example.com/lib", List.of(pkg));
        ConformanceSchema.SchemaClass projected = validator.conformanceSchema().classNamed("Book");

        assertTrue(projected.declaredFeatureNames().contains("wordCount"),
                "the class answers to it: " + projected.declaredFeatureNames());
        assertTrue(projected.checkedFeatures().stream().noneMatch(f -> f.name().equals("wordCount")),
                "but nothing persists it, so there is nothing to check");

        InMemoryProject p = (InMemoryProject) conformant();
        p.element(ModelElementId.fromString("b1")).setAttribute("wordCount", 80_000);
        assertEquals(List.of(), codes(validator.validate(p)),
                "a value under a transient feature's name is not a violation. If this reports anything, the "
                        + "projection has narrowed its declared set to the features it walks");

        p.element(ModelElementId.fromString("b1")).setAttribute("noSuchFeature", 1);
        assertEquals(List.of("undeclared-feature"), codes(validator.validate(p)),
                "and the rule still works -- a name the class does not answer to at all IS reported, so the "
                        + "assertion above is about width rather than about the rule being switched off");
    }

    @Test
    void aNameTwoPackagesDeclareIsAmbiguousRatherThanGuessedOrThrown() {
        EPackage other = EcoreFactory.eINSTANCE.createEPackage();
        other.setName("other");
        other.setNsURI("http://example.com/other");
        EClass otherBook = EcoreFactory.eINSTANCE.createEClass();
        otherBook.setName("Book");
        other.getEClassifiers().add(otherBook);

        InMemoryProject p = new InMemoryProject();
        p.addElement(writer("w1"));
        p.addElement(book("b1", "w1"));

        List<Violation> found =
                new EcoreModelValidator("bundle", List.of(library(), other)).validate(p);

        assertEquals(List.of("ambiguous-type"), codes(found),
                "EmfTypes throws on this when rebuilding EMF, which is right there. A validator that throws "
                        + "inside a commit reports nothing, and under the FLAG posture that reads exactly like "
                        + "a conformant model");
    }

    // ---- the incremental contract --------------------------------------------------------------------------

    @Test
    void anIncrementalValidationOfAnAttributeEditEqualsTheFullOne() {
        InMemoryProject p = (InMemoryProject) conformant();
        p.element(ModelElementId.fromString("b1")).setAttribute("category", "Cookery");
        ChangePackage change = new ChangePackage(List.<AbstractOperation>of(
                new AttributeOperation(ModelElementId.fromString("b1"), "category", "Biography", "Cookery")), LOG);

        assertEquals(codes(validator().validate(p)), codes(validator().validate(p, change)),
                "ADR 0013's contract: given a conformant base, the incremental result equals the full one");
    }

    @Test
    void aDeleteThatDanglesAReferrerIsFoundByTheIncrementalPathToo() {
        InMemoryProject p = (InMemoryProject) conformant();
        p.removeElement(ModelElementId.fromString("w1"));
        ChangePackage change = new ChangePackage(List.<AbstractOperation>of(
                new CreateDeleteOperation(List.of(writer("w1")), true)), LOG);

        List<Violation> incremental = validator().validate(p, change);

        assertEquals(codes(validator().validate(p)), codes(incremental),
                "the deleted element is gone from `resulting`, so the check has to arrive via its referrers "
                        + "-- which is the only reason a structural change needs the scan at all");
        assertEquals(List.of("dangling-reference"), codes(incremental));
        assertEquals("b1", incremental.get(0).elementId());
    }

    @Test
    void anAttributeEditNeedsNoReferrerScanAndFindsNothingItShouldNot() {
        InMemoryProject p = (InMemoryProject) conformant();
        ChangePackage change = new ChangePackage(List.<AbstractOperation>of(
                new AttributeOperation(ModelElementId.fromString("b1"), "title", "Foundation", "Foundation")), LOG);

        assertEquals(List.of(), validator().validate(p, change));
    }
}
