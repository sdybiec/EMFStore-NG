package com.humanfactor.emf.repository.clientkit.emf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.mapping.ChangeFidelity;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelArtifact;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBinding;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBindings;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;
import org.junit.jupiter.api.Test;

/**
 * The EMF reference {@link MetamodelBinding} (ADR 0011): it reports the metamodel nsURI, offers live-recorder change
 * capture and a schema-derived conflict policy, and serializes the metamodel to an {@code .ecore}
 * {@link MetamodelArtifact} that the {@link EmfMetamodelBindingProvider} (discovered via {@code ServiceLoader}) can
 * parse back into an equivalent binding.
 */
class EmfMetamodelBindingTest {

    private static final String NS_URI = "http://example.org/library";

    /** library: Book{title:EString, authors:Author[* containment ordered]} · Author{name:EString} */
    private static EPackage libraryMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI(NS_URI);
        lib.setNsPrefix("lib");

        EClass author = f.createEClass();
        author.setName("Author");
        EAttribute name = f.createEAttribute();
        name.setName("name");
        name.setEType(EcorePackage.Literals.ESTRING);
        author.getEStructuralFeatures().add(name);

        EClass book = f.createEClass();
        book.setName("Book");
        EAttribute title = f.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        book.getEStructuralFeatures().add(title);
        EReference authors = f.createEReference();
        authors.setName("authors");
        authors.setEType(author);
        authors.setContainment(true);
        authors.setUpperBound(-1);
        authors.setOrdered(true);
        book.getEStructuralFeatures().add(authors);

        lib.getEClassifiers().add(book);
        lib.getEClassifiers().add(author);
        return lib;
    }

    @Test
    void bundlesItsCollaborators() {
        EmfMetamodelBinding binding = new EmfMetamodelBinding(libraryMetamodel());

        assertEquals(NS_URI, binding.metamodelId());
        assertEquals(NS_URI, binding.mapper().metamodelId());
        assertEquals(ChangeFidelity.LIVE_RECORDER, binding.changeFidelity());

        XMIResource resource = new XMIResourceImpl();
        assertTrue(binding.liveRecorder(resource).isPresent(), "EMF offers a live NotificationChangeRecorder");
        assertTrue(binding.conflictPolicy(resource).isPresent(), "EMF derives a conflict policy from the schema");
        assertTrue(binding.conflictPolicy(resource).orElseThrow().isOrdered("authors"), "ordered containment");

        // The containment policy is CONTRIBUTED, not merely non-null: the shared contract returns early when a
        // binding answers empty, so deleting this override would leave the TCK green. This is what notices.
        assertTrue(binding.containmentPolicy(resource).isPresent(), "EMF derives containment from the schema");
        assertTrue(binding.containmentPolicy(resource).orElseThrow().isContainment("authors"),
                "`Book.authors` is the metamodel's one containment reference");
        assertFalse(binding.containmentPolicy(resource).orElseThrow().isContainment("title"),
                "an attribute holds a datatype, not children");

        MetamodelArtifact artifact = binding.metamodelArtifact().orElseThrow();
        assertEquals(NS_URI, artifact.metamodelId());
        assertEquals(MetamodelArtifact.ECORE, artifact.format());
        assertFalse(artifact.bytes().length == 0, "the .ecore serialization is non-empty");
    }

    @Test
    void providerRebuildsTheBindingFromTheArtifact() {
        MetamodelArtifact artifact = new EmfMetamodelBinding(libraryMetamodel()).metamodelArtifact().orElseThrow();

        MetamodelBinding<?> rebuilt = new EmfMetamodelBindingProvider().bind(artifact).orElseThrow();
        assertEquals(NS_URI, rebuilt.metamodelId());

        // a non-Ecore artifact is not this provider's format
        assertTrue(new EmfMetamodelBindingProvider().bind(
                new MetamodelArtifact(NS_URI, "jsonld-context", new byte[0])).isEmpty());
    }

    @Test
    void discoveredViaServiceLoader() {
        MetamodelArtifact artifact = new EmfMetamodelBinding(libraryMetamodel()).metamodelArtifact().orElseThrow();

        MetamodelBindings registry = MetamodelBindings.serviceLoaded();
        assertTrue(registry.frameworks().contains("emf"), "the EMF provider is registered via META-INF/services");
        MetamodelBinding<?> resolved = registry.forMetamodel(artifact).orElseThrow();
        assertEquals(NS_URI, resolved.metamodelId());
    }
}
