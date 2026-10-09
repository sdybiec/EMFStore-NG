package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import com.humanfactor.emf.repository.clientkit.mapping.ContentTypeHandler;
import com.humanfactor.emf.repository.clientkit.testkit.ContentTypeHandlerContract;

import java.util.Optional;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;

/**
 * The EMF handler under the neutral {@link ContentTypeHandlerContract} (ADR 0014 phase 6). {@link
 * EmfContentTypeHandlerTest} next door asserts what is specific to EMF — the legacy bare-nsURI reading, the
 * {@code onRegistered} hook firing only on a real addition; this asserts what is true of <em>every</em> family, so the
 * three handlers in the tree are compared rather than each being correct against its own test.
 *
 * <p>EMF supplies no {@code upgradable()}: its nsURI is stable by construction, which is the premise ADR 0014 was
 * written because Cambium breaks. So it is this run that pins the other side of the upgrade laws — that a family
 * proposing no upgrade <em>refuses</em> to perform one rather than handing the state back untranslated.
 */
class EmfContentTypeHandlerConformanceTest extends ContentTypeHandlerContract {

    private static final String NS = "http://example.org/conformance/notes/1.0";

    private final MetamodelRegistry registry = new MetamodelRegistry().register(notes());
    private final EmfContentTypeHandler handler = new EmfContentTypeHandler(registry);

    @Override
    protected ContentTypeHandler handler() {
        return handler;
    }

    @Override
    protected ContentType ownContentType() {
        return ContentType.of(ContentType.SCHEME_EMF, NS);
    }

    /** EMF's whole Option B(i): the registered metamodel's {@code .ecore} is what a peer fetches and registers. */
    @Override
    protected Optional<ContentType> withBackingArtifact() {
        return Optional.of(ownContentType());
    }

    private static EPackage notes() {
        EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
        pkg.setName("notes");
        pkg.setNsPrefix("n");
        pkg.setNsURI(NS);
        EClass note = EcoreFactory.eINSTANCE.createEClass();
        note.setName("Note");
        EAttribute title = EcoreFactory.eINSTANCE.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        note.getEStructuralFeatures().add(title);
        pkg.getEClassifiers().add(note);
        return pkg;
    }
}
