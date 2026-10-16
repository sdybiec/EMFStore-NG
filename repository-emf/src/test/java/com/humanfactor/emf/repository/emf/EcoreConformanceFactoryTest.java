package com.humanfactor.emf.repository.emf;

import com.humanfactor.emf.repository.clientkit.emf.EmfMetamodels;
import com.humanfactor.emf.repository.validate.ModelValidator;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Whether the factory builds a validator from real {@code .ecore} bytes, and — the half that matters more —
 * whether it stays quiet when it cannot.
 *
 * <h2>Why "returns empty" needs testing at all</h2>
 *
 * <p>{@code RepositoryService} calls the factory inside {@code commit.validate}, before it asks the
 * {@code ConformancePolicy} for a posture, and caches the answer per metamodel id. Two consequences follow, and
 * each has a test here:
 *
 * <ul>
 *   <li><b>A throw comes out of {@code commit}</b> — failing a write for every writer, including one the policy
 *       would have declined to govern. So nothing may escape {@code create}.</li>
 *   <li><b>An empty answer is indistinguishable from an ungoverned project</b> (the scoping note's §8). That is
 *       the failure this slice could most easily ship: install the factory, see no violations ever, and conclude
 *       the models conform. Hence {@link EcoreConformance#validatorFor} — the same work, throwing — so an
 *       assembler can prove at startup that the artifact it is about to rely on actually parses.</li>
 * </ul>
 */
class EcoreConformanceFactoryTest {

    private static final String NS_URI = "http://example.com/tiny";

    /** The artifact a client really uploads: {@code toEcoreBundle} of the package it generated from. */
    private static byte[] realArtifact() {
        EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
        pkg.setName("tiny");
        pkg.setNsURI(NS_URI);
        pkg.setNsPrefix("tiny");
        EClass note = EcoreFactory.eINSTANCE.createEClass();
        note.setName("Note");
        EAttribute text = EcoreFactory.eINSTANCE.createEAttribute();
        text.setName("text");
        text.setEType(EcorePackage.eINSTANCE.getEString());
        note.getEStructuralFeatures().add(text);
        pkg.getEClassifiers().add(note);
        return EmfMetamodels.toEcoreBundle(pkg);
    }

    @Test
    void itBuildsAValidatorFromTheBytesAClientReallyUploads() {
        Optional<ModelValidator> built = new EcoreConformance().create(NS_URI, realArtifact());

        assertTrue(built.isPresent(), "the factory could not read an .ecore produced by toEcoreBundle");
        EcoreModelValidator validator = assertInstanceOf(EcoreModelValidator.class, built.get());
        assertEquals(NS_URI, validator.metamodelId());
        assertTrue(validator.knownTypes().contains("Note"), validator.knownTypes().toString());
    }

    @Test
    void aMultiPackageBundleCarriesEveryPackagesClasses() {
        EPackage main = EcoreFactory.eINSTANCE.createEPackage();
        main.setName("main");
        main.setNsURI("http://example.com/main");
        EClass holder = EcoreFactory.eINSTANCE.createEClass();
        holder.setName("Holder");
        main.getEClassifiers().add(holder);

        EPackage other = EcoreFactory.eINSTANCE.createEPackage();
        other.setName("other");
        other.setNsURI("http://example.com/other");
        EClass held = EcoreFactory.eINSTANCE.createEClass();
        held.setName("Held");
        other.getEClassifiers().add(held);

        org.eclipse.emf.ecore.EReference ref = EcoreFactory.eINSTANCE.createEReference();
        ref.setName("held");
        ref.setEType(held);
        ref.setUpperBound(-1);
        holder.getEStructuralFeatures().add(ref);

        EcoreModelValidator validator =
                new EcoreConformance().validatorFor("bundle", EmfMetamodels.toEcoreBundle(main));

        assertTrue(validator.knownTypes().containsAll(java.util.List.of("Holder", "Held")),
                "toEcoreBundle serialises every reachable package into one blob so a cross-metamodel "
                        + "reference's target class travels with it: " + validator.knownTypes());
    }

    @Test
    void aSubPackagesClassesAreIndexedToo() {
        EPackage parent = EcoreFactory.eINSTANCE.createEPackage();
        parent.setName("parent");
        parent.setNsURI("http://example.com/parent");
        EClass top = EcoreFactory.eINSTANCE.createEClass();
        top.setName("Top");
        parent.getEClassifiers().add(top);

        EPackage sub = EcoreFactory.eINSTANCE.createEPackage();
        sub.setName("sub");
        sub.setNsURI("http://example.com/parent/sub");
        EClass nested = EcoreFactory.eINSTANCE.createEClass();
        nested.setName("Nested");
        sub.getEClassifiers().add(nested);
        parent.getESubpackages().add(sub);

        EcoreModelValidator validator =
                new EcoreConformance().validatorFor("http://example.com/parent",
                        EmfMetamodels.toEcoreBundle(parent));

        assertTrue(validator.knownTypes().contains("Nested"),
                "a nested EPackage's classes are as declared as the top level's: " + validator.knownTypes());
    }

    // ---- the quiet failures --------------------------------------------------------------------------------

    @Test
    void bytesThatAreNotEcoreGiveAnEmptyAnswerRatherThanAnException() {
        Optional<ModelValidator> built =
                new EcoreConformance().create("rubric-json", "{\"classes\":{}}".getBytes(StandardCharsets.UTF_8));

        assertTrue(built.isEmpty(), "another family's artifact is simply not this factory's");
    }

    @Test
    void malformedBytesGiveAnEmptyAnswerRatherThanAnException() {
        assertTrue(new EcoreConformance().create(NS_URI, new byte[] {1, 2, 3}).isEmpty(),
                "the factory runs inside commit.validate, before the posture is chosen -- a throw here fails "
                        + "the write for every writer, including one the policy declined to govern");
    }

    @Test
    void noStoredArtifactGivesAnEmptyAnswer() {
        assertTrue(new EcoreConformance().create(NS_URI, new byte[0]).isEmpty());
        assertTrue(new EcoreConformance().create(NS_URI, null).isEmpty());
    }

    @Test
    void anEcoreThatDeclaresNoClassIsRefusedRatherThanEnforced() {
        EPackage empty = EcoreFactory.eINSTANCE.createEPackage();
        empty.setName("empty");
        empty.setNsURI("http://example.com/empty");
        byte[] artifact = EmfMetamodels.toEcoreBundle(empty);

        assertTrue(new EcoreConformance().create("http://example.com/empty", artifact).isEmpty(),
                "a validator built from a classless metamodel would report unknown-type for every element and "
                        + "so refuse every commit. That is a bad artifact, not a bad model");
    }

    @Test
    void validatorForThrowsWhereCreateWouldHaveGoneQuiet() {
        EcoreConformance factory = new EcoreConformance();

        assertThrows(RuntimeException.class, () -> factory.validatorFor(NS_URI, new byte[] {1, 2, 3}));
        assertThrows(IllegalArgumentException.class, () -> factory.validatorFor(NS_URI, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> factory.validatorFor(NS_URI, null));
    }
}
