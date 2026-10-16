package com.humanfactor.emf.repository.emf;

import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.validate.Violation;

import org.eclipse.emf.common.util.EMap;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EEnumLiteral;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>The validator accepts what the mapper actually writes.</b> A real EMF model goes through the real
 * {@code EmfModelMapper}, the result is validated against the same metamodel, and the answer must be <i>no
 * violations</i>.
 *
 * <h2>Why this is the most valuable test of the slice</h2>
 *
 * <p>Every other test here constructs a {@code ModelElement} by hand and so proves only that the validator
 * agrees with <em>my</em> idea of what a mapped element looks like. The neutral model cannot carry an EMF value
 * as itself, so {@code EmfModelMapper} transforms several kinds on the way through — an enum becomes its literal
 * <em>name</em>, a custom datatype becomes its EMF <em>factory string</em>, a feature-map member is dropped in
 * favour of the group that holds it, an unset feature is simply absent. A validator that expected the EMF form
 * of any of those would report a violation on every instance of it, and under {@code REJECT} that refuses every
 * commit — governance that fails closed on a conformant model is worse than no governance at all.
 *
 * <p>So the metamodel below is chosen for its <em>encodings</em> rather than its realism, and names each one:
 *
 * <ul>
 *   <li>{@code EString} — carried as itself;</li>
 *   <li>{@code EInt} with {@code lowerBound="1"} and a default — the class of feature that is <b>required and
 *       absent</b> in every mapped element that never set it, because the mapper stores only what is
 *       {@code eIsSet}. This is the 231-feature false-positive class on Sonoteca's metamodel;</li>
 *   <li>{@code EBoolean} with {@code lowerBound="1"} — the same, for a primitive with no literal default;</li>
 *   <li>an {@code EEnum} — travels as a literal name, not an {@code Enumerator};</li>
 *   <li>{@code EDate} — a custom datatype, so it travels as a factory string, not a {@code java.util.Date};</li>
 *   <li>a many-valued {@code EString} with an upper bound — read from {@code allMultiAttributes}, not
 *       {@code attributes};</li>
 *   <li>a required single-valued {@code EReference} — set, so it must <em>not</em> be reported;</li>
 *   <li>an {@code EMap} — stored as cells on the owner rather than as reference targets, so a naive reference
 *       check would call its multiplicity zero.</li>
 * </ul>
 *
 * <p>The complementary case — the real {@code library220} metamodel and its 30k-element Gutenberg instance,
 * which carry a feature-map group and a cross-metamodel reference — is exercised in
 * {@code repository-integration-tests}, where that fixture lives.
 */
class EcoreConformanceAgreesWithTheMapperTest {

    private EPackage metamodel;
    private EClass taskClass;
    private EClass personClass;
    private EEnum priority;

    private EPackage build() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EcorePackage e = EcorePackage.eINSTANCE;

        EPackage pkg = f.createEPackage();
        pkg.setName("plan");
        pkg.setNsURI("http://example.com/plan");
        pkg.setNsPrefix("plan");

        priority = f.createEEnum();
        priority.setName("Priority");
        for (String name : List.of("Low", "High")) {
            EEnumLiteral literal = f.createEEnumLiteral();
            literal.setName(name);
            literal.setValue(priority.getELiterals().size());
            priority.getELiterals().add(literal);
        }
        pkg.getEClassifiers().add(priority);

        personClass = f.createEClass();
        personClass.setName("Person");
        personClass.getEStructuralFeatures().add(attribute(f, "name", e.getEString(), 0, 1));
        pkg.getEClassifiers().add(personClass);

        // An EMap feature: an entry class whose instance class is java.util.Map$Entry (how Ecore models EMaps).
        EClass labelEntry = f.createEClass();
        labelEntry.setName("LabelEntry");
        labelEntry.setInstanceClassName("java.util.Map$Entry");
        labelEntry.getEStructuralFeatures().add(attribute(f, "key", e.getEString(), 0, 1));
        labelEntry.getEStructuralFeatures().add(attribute(f, "value", e.getEString(), 0, 1));
        pkg.getEClassifiers().add(labelEntry);

        taskClass = f.createEClass();
        taskClass.setName("Task");
        taskClass.getEStructuralFeatures().add(attribute(f, "title", e.getEString(), 1, 1));
        EAttribute effort = attribute(f, "effort", e.getEInt(), 1, 1);
        effort.setDefaultValueLiteral("1");
        taskClass.getEStructuralFeatures().add(effort);
        taskClass.getEStructuralFeatures().add(attribute(f, "done", e.getEBoolean(), 1, 1));
        taskClass.getEStructuralFeatures().add(attribute(f, "priority", priority, 0, 1));
        taskClass.getEStructuralFeatures().add(attribute(f, "due", e.getEDate(), 0, 1));
        taskClass.getEStructuralFeatures().add(attribute(f, "tags", e.getEString(), 0, 3));
        EReference owner = f.createEReference();
        owner.setName("owner");
        owner.setEType(personClass);
        owner.setLowerBound(1);
        owner.setUpperBound(1);
        taskClass.getEStructuralFeatures().add(owner);
        EReference people = f.createEReference();
        people.setName("people");
        people.setEType(personClass);
        people.setContainment(true);
        people.setUpperBound(-1);
        taskClass.getEStructuralFeatures().add(people);
        EReference labels = f.createEReference();
        labels.setName("labels");
        labels.setEType(labelEntry);
        labels.setContainment(true);
        labels.setUpperBound(-1);
        taskClass.getEStructuralFeatures().add(labels);
        pkg.getEClassifiers().add(taskClass);

        return pkg;
    }

    private static EAttribute attribute(EcoreFactory f, String name, EClassifier type, int lower, int upper) {
        EAttribute a = f.createEAttribute();
        a.setName(name);
        a.setEType(type);
        a.setLowerBound(lower);
        a.setUpperBound(upper);
        return a;
    }

    /** Maps a model built under {@link #metamodel} through the production mapper. */
    private Project mapped(boolean setEverySettableFeature) {
        EmfModelMapper mapper = new EmfModelMapper();
        metamodel = build();
        ResourceSet rs = mapper.newResourceSet(metamodel);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("plan.xmi"));

        EObject task = EcoreUtil.create(taskClass);
        resource.setID(task, "t1");
        task.eSet(feature(taskClass, "title"), "Ship the slice");
        EObject person = EcoreUtil.create(personClass);
        resource.setID(person, "p1");
        person.eSet(feature(personClass, "name"), "Ada");
        @SuppressWarnings("unchecked")
        List<EObject> people = (List<EObject>) task.eGet(feature(taskClass, "people"));
        people.add(person);
        task.eSet(feature(taskClass, "owner"), person);

        if (setEverySettableFeature) {
            task.eSet(feature(taskClass, "priority"), priority.getEEnumLiteral("High").getInstance());
            task.eSet(feature(taskClass, "due"), new Date(1_700_000_000_000L));
            task.eSet(feature(taskClass, "done"), Boolean.TRUE);
            task.eSet(feature(taskClass, "effort"), 5);
            @SuppressWarnings("unchecked")
            List<String> tags = (List<String>) task.eGet(feature(taskClass, "tags"));
            tags.addAll(List.of("slice", "ecore"));
            @SuppressWarnings("unchecked")
            EMap<String, String> labels = (EMap<String, String>) task.eGet(feature(taskClass, "labels"));
            labels.put("area", "conformance");
        }

        resource.getContents().add(task);
        return mapper.toProject(resource);
    }

    private static EStructuralFeature feature(EClass eClass, String name) {
        EStructuralFeature f = eClass.getEStructuralFeature(name);
        assertNotNull(f, "no feature '" + name + "' on " + eClass.getName());
        return f;
    }

    private List<Violation> validate(Project project) {
        return new EcoreModelValidator(metamodel.getNsURI(), List.of(metamodel)).validate(project);
    }

    // ---- the claim -----------------------------------------------------------------------------------------

    @Test
    void aFullyPopulatedModelThroughTheRealMapperProducesNoViolations() {
        Project project = mapped(true);

        assertEquals(List.of(), validate(project),
                "every encoding the mapper applies -- enum literal name, EDate factory string, multi-valued "
                        + "attribute list, EMap cells -- must be the form the validator expects");
    }

    @Test
    void aModelThatLeftEveryOptionalAndDefaultedFeatureUnsetAlsoProducesNoViolations() {
        Project project = mapped(false);

        assertEquals(List.of(), validate(project),
                "`effort` and `done` are lowerBound=1 and were never set, so the mapper did not store them. "
                        + "EMF does not report either, because eGet answers a default rather than null -- and a "
                        + "validator that did would refuse this commit");
    }

    @Test
    void andTheEncodingsAreWhatThisTestThinksTheyAre() {
        // Guards the test itself: if the mapper stopped encoding these this way, the assertions above would
        // still pass while testing something else entirely.
        ModelElement task = mapped(true).element(ModelElementId.fromString("t1"));

        assertEquals("High", task.getAttribute("priority"),
                "an enum travels as its literal name, not as an Enumerator");
        assertTrue(task.getAttribute("due") instanceof String,
                "EDate is not a native scalar, so it travels as its EMF factory string: "
                        + task.getAttribute("due"));
        assertEquals(List.of("slice", "ecore"), task.allMultiAttributes().get("tags"),
                "a many-valued attribute lives in allMultiAttributes, not attributes");
        assertEquals(1, task.allMaps().getOrDefault("labels", java.util.Map.of()).size(),
                "an EMap's cells live on the owner, not as reference targets");
        assertEquals(5, task.getAttribute("effort"), "a set primitive is carried as itself");
    }

    @Test
    void andAnUnsetRequiredPrimitiveReallyIsAbsentFromTheMappedElement() {
        ModelElement task = mapped(false).element(ModelElementId.fromString("t1"));

        assertTrue(!task.attributes().containsKey("effort"),
                "the premise of the under-reporting rule: toModelElement stores a feature only when eIsSet");
        assertTrue(!task.attributes().containsKey("done"), task.attributes().toString());
    }
}
