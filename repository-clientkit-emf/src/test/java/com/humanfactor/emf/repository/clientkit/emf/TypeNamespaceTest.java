package com.humanfactor.emf.repository.clientkit.emf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

/**
 * A Vellum element carries its type as a bare {@code EClass} <b>name</b>, and a name is not a key across
 * packages.
 *
 * <h2>What this was</h2>
 * {@code EmfTypes.resolve} took the first match it found — preferred package, then reachable, then the registry.
 * With two metamodels each declaring {@code Book}, an element written as {@code ledger::Book} was rebuilt as
 * {@code catalog::Book}: the wrong class, carrying the wrong feature set, with nothing raised at any layer.
 * <b>A checkout that returns the wrong model is worse than one that fails</b>, because the result looks like a
 * successful one and the loss is discovered later, by someone who was not there.
 *
 * <p>Multi-package projects are not exotic here — the resolver exists <em>because</em> a model can reference a
 * type from another metamodel ({@code Library.patrons → Person}), and the production metamodel this repository
 * measures fidelity against is two {@code .ecore} files plus an inherited external package.
 *
 * <h2>What it is now, and what it still is not</h2>
 * An ambiguous name is refused. That does not let the neutral model <em>say</em> which class was meant: closing
 * it that way means namespacing {@code ModelElement.type()}, which is a change to the wire format, the operation
 * stream, the merge and the transpiled engine's byte parity, against 81 production call sites that compare the
 * type to a bare string. This closes the half that can be closed without moving the wire — the half where the
 * system produces a confident wrong answer.
 *
 * <p>{@link #anExternalTypeWithNoCollisionStillResolves()} is the control. A refusal that also refused the
 * legitimate cross-package case would be a regression wearing a fix's clothes, and the whole reason this
 * resolver searches more than one package is that case.
 */
class TypeNamespaceTest {

    private final EmfModelMapper mapper = new EmfModelMapper();

    private static final ModelElementId B0 = ModelElementId.fromString("b0");

    @Test
    void aCollidingTypeNameIsRefusedRatherThanGuessed() {
        EPackage catalog = EcoreFixtures.packageNamed("catalog", "https://example.org/catalog/1", "Book", "isbn");
        EPackage ledger = EcoreFixtures.packageNamed("ledger", "https://example.org/ledger/1", "Book", "account");

        Project project = projectHolding(ledger, "Book", "account", "A-1");
        assertEquals("Book", project.element(B0).type(),
                "the neutral element carries the simple name — which is the whole difficulty");

        ResourceSet reading = mapper.newResourceSet(catalog);
        reading.getPackageRegistry().put(ledger.getNsURI(), ledger);

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> mapper.toResource(project, catalog, reading, URI.createURI("out.xmi")),
                "the rebuild picked one of two Books rather than refusing: whichever it picked, half the time it "
                        + "is the wrong class and nothing says so");

        assertTrue(refused.getMessage().contains(catalog.getNsURI())
                        && refused.getMessage().contains(ledger.getNsURI()),
                "the refusal must name both metamodels, because the only way out of it is to change one of "
                        + "them: " + refused.getMessage());
    }

    /**
     * The control: a type from another package, with no collision, still resolves.
     *
     * <p>This is the case the resolver was written for — {@code Person} lives in a package reachable only
     * through the reference that targets it. If the ambiguity check refused this, it would have closed the gap
     * by breaking the feature.
     */
    @Test
    void anExternalTypeWithNoCollisionStillResolves() {
        EPackage people = EcoreFixtures.packageNamed("people", "https://example.org/people/1", "Person", "name");
        EPackage library = EcoreFixtures.packageNamed("library", "https://example.org/library/1", "Library", "title");
        EClass libraryClass = (EClass) library.getEClassifier("Library");
        EClass personClass = (EClass) people.getEClassifier("Person");
        EReference patrons = EcoreFactory.eINSTANCE.createEReference();
        patrons.setName("patrons");
        patrons.setEType(personClass);
        patrons.setContainment(true);
        patrons.setUpperBound(-1);
        libraryClass.getEStructuralFeatures().add(patrons);

        ResourceSet writing = mapper.newResourceSet(library);
        writing.getPackageRegistry().put(people.getNsURI(), people);
        XMIResource source = (XMIResource) writing.createResource(URI.createURI("in.xmi"));
        EObject lib = library.getEFactoryInstance().create(libraryClass);
        EObject person = people.getEFactoryInstance().create(personClass);
        person.eSet(personClass.getEStructuralFeature("name"), "Ada");
        @SuppressWarnings("unchecked")
        java.util.List<EObject> patronList = (java.util.List<EObject>) lib.eGet(patrons);
        patronList.add(person);
        source.getContents().add(lib);
        source.setID(lib, "l0");
        source.setID(person, "p0");

        Project project = mapper.toProject(source);

        ResourceSet reading = mapper.newResourceSet(library);
        reading.getPackageRegistry().put(people.getNsURI(), people);
        XMIResource out = mapper.toResource(project, library, reading, URI.createURI("out.xmi"));

        // Person is a containment child of Library, so it is nested rather than a root of the resource.
        EObject rebuiltLibrary = out.getContents().get(0);
        @SuppressWarnings("unchecked")
        java.util.List<EObject> rebuiltPatrons = (java.util.List<EObject>) rebuiltLibrary.eGet(
                rebuiltLibrary.eClass().getEStructuralFeature("patrons"));
        EObject rebuilt = rebuiltPatrons.isEmpty() ? null : rebuiltPatrons.get(0);
        assertNotNull(rebuilt, "the external Person no longer reconstructs under Library.patrons");
        assertEquals(people.getNsURI(), rebuilt.eClass().getEPackage().getNsURI());
    }

    /**
     * One metamodel <em>loaded</em> twice is one candidate.
     *
     * <p>The resolver looks in the preferred package and again in the registry, and a metamodel routinely
     * arrives by both routes — registered once by the runtime and loaded again from its {@code .ecore} — which
     * yields two distinct {@code EPackage} objects carrying the same {@code nsURI}. Keying candidates on object
     * identity would make that ordinary arrangement look like a collision and refuse an ordinary checkout, so
     * this builds the two-instance case rather than registering one instance twice, which dedupes either way and
     * proves nothing. (It was written the weaker way first, and the falsification caught it: swapping the key
     * for an identity hash left the test green.)
     */
    @Test
    void oneMetamodelLoadedTwiceIsNotAnAmbiguity() {
        EPackage catalog = EcoreFixtures.packageNamed("catalog", "https://example.org/catalog/1", "Book", "isbn");
        EPackage sameAgain = EcoreFixtures.packageNamed("catalog", "https://example.org/catalog/1", "Book", "isbn");
        assertNotSame(catalog, sameAgain, "the point of this case is two objects, one nsURI");

        Project project = projectHolding(catalog, "Book", "isbn", "978-1");

        ResourceSet reading = mapper.newResourceSet(catalog);
        reading.getPackageRegistry().put(sameAgain.getNsURI(), sameAgain); // the second load, same namespace

        XMIResource out = mapper.toResource(project, catalog, reading, URI.createURI("out.xmi"));
        assertEquals(catalog.getNsURI(), out.getContents().get(0).eClass().getEPackage().getNsURI());
    }

    /** A one-element project holding an instance of {@code pkg}'s {@code className}, id {@code b0}. */
    private Project projectHolding(EPackage pkg, String className, String feature, String value) {
        ResourceSet writing = mapper.newResourceSet(pkg);
        XMIResource source = (XMIResource) writing.createResource(URI.createURI("in.xmi"));
        EClass type = (EClass) pkg.getEClassifier(className);
        EObject instance = pkg.getEFactoryInstance().create(type);
        instance.eSet(type.getEStructuralFeature(feature), value);
        source.getContents().add(instance);
        source.setID(instance, B0.value());
        return mapper.toProject(source);
    }
}
