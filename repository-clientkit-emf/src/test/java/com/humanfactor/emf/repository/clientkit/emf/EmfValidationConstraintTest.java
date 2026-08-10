package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.integrity.IntegrityChecker;
import com.humanfactor.emf.repository.integrity.IntegrityViolation;
import com.humanfactor.emf.repository.integrity.ReferentialIntegrityConstraint;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;

import org.eclipse.emf.common.util.BasicDiagnostic;
import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.common.util.DiagnosticChain;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EValidator;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.impl.EValidatorRegistryImpl;
import org.eclipse.emf.ecore.util.Diagnostician;
import org.eclipse.emf.ecore.util.EObjectValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The EMF Validation integrity binding (spec §8.5): EMF's validation framework runs over the
 * materialized project state and its diagnostics surface as {@link IntegrityViolation}s. The
 * metamodel below has a required {@code Book.title}, so the intrinsic multiplicity constraint
 * fires when it is unset; a custom {@link EValidator} demonstrates a domain constraint.
 */
class EmfValidationConstraintTest {

    private final EmfModelMapper mapper = new EmfModelMapper();
    private final ModelElementId bookId = ModelElementId.fromString("book");
    private final ModelElementId ghost = ModelElementId.fromString("ghost");

    private EPackage library;

    @BeforeEach
    void setUp() {
        library = buildMetamodel();
    }

    /** Book { title : EString [1..1] (required), editor : Author [0..1] (cross-ref) } */
    private EPackage buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/val");
        lib.setNsPrefix("lib");

        EClass author = f.createEClass();
        author.setName("Author");

        EClass bookClass = f.createEClass();
        bookClass.setName("Book");
        EAttribute title = f.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        title.setLowerBound(1); // required → intrinsic EMF Validation constraint
        bookClass.getEStructuralFeatures().add(title);
        EReference editor = f.createEReference();
        editor.setName("editor");
        editor.setEType(author);
        bookClass.getEStructuralFeatures().add(editor);

        lib.getEClassifiers().add(bookClass);
        lib.getEClassifiers().add(author);
        return lib;
    }

    @Test
    void intrinsicRequiredFeatureConstraintFlagsUnsetTitle() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(bookId, "Book")); // title left unset

        List<IntegrityViolation> violations = new EmfValidationConstraint(mapper, library).check(p);

        assertEquals(1, violations.size());
        IntegrityViolation v = violations.get(0);
        assertEquals("emf-validation", v.constraint());
        assertTrue(v.elements().contains(bookId));
        assertTrue(v.message().contains("title"), "diagnostic should name the required feature");
    }

    @Test
    void cleanModelHasNoViolations() {
        InMemoryProject p = new InMemoryProject();
        ModelElement b = ModelElement.create(bookId, "Book");
        b.setAttribute("title", "EMF"); // required feature satisfied
        p.addElement(b);

        assertTrue(new EmfValidationConstraint(mapper, library).check(p).isEmpty());
    }

    @Test
    void customEValidatorConstraintIsSurfacedAsAViolation() {
        InMemoryProject p = new InMemoryProject();
        ModelElement b = ModelElement.create(bookId, "Book");
        b.setAttribute("title", "forbidden"); // satisfies multiplicity, violates the domain rule
        p.addElement(b);

        // A domain EValidator: Book.title must not be "forbidden" (extends the intrinsic checks).
        EValidator domainRule = new EObjectValidator() {
            @Override
            public boolean validate(EClass eClass, EObject eObject,
                                    DiagnosticChain diagnostics, Map<Object, Object> context) {
                boolean ok = super.validate(eClass, eObject, diagnostics, context);
                Object title = eObject.eGet(eObject.eClass().getEStructuralFeature("title"));
                if ("forbidden".equals(title)) {
                    if (diagnostics != null) {
                        diagnostics.add(new BasicDiagnostic(Diagnostic.ERROR, "test.domain", 0,
                                "Book.title must not be 'forbidden'", new Object[]{eObject}));
                    }
                    ok = false;
                }
                return ok;
            }
        };
        // Register the domain validator for this metamodel, delegating everything else to the default.
        EValidator.Registry registry = new EValidatorRegistryImpl(EValidator.Registry.INSTANCE);
        registry.put(library, domainRule);
        Diagnostician diagnostician = new Diagnostician(registry);

        List<IntegrityViolation> violations = new EmfValidationConstraint(
                mapper, library, diagnostician, Diagnostic.WARNING).check(p);

        assertEquals(1, violations.size());
        assertEquals("emf-validation", violations.get(0).constraint());
        assertTrue(violations.get(0).message().contains("forbidden"));
        assertTrue(violations.get(0).elements().contains(bookId));
    }

    @Test
    void composesWithOtherConstraintsInTheChecker() {
        InMemoryProject p = new InMemoryProject();
        ModelElement b = ModelElement.create(bookId, "Book"); // title unset → emf-validation
        b.references("editor").add(ghost);                    // dangling → referential-integrity
        p.addElement(b);

        List<IntegrityViolation> violations = new IntegrityChecker(
                new ReferentialIntegrityConstraint(),
                new EmfValidationConstraint(mapper, library)).check(p);

        assertEquals(2, violations.size());
        assertTrue(violations.stream().anyMatch(v -> v.constraint().equals("referential-integrity")));
        assertTrue(violations.stream().anyMatch(v -> v.constraint().equals("emf-validation")));
    }
}
