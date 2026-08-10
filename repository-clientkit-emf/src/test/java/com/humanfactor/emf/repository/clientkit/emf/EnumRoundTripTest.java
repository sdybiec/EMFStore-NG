package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.transport.WireCodec;

import org.eclipse.emf.common.util.Enumerator;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * A {@code BookCategory} enum value survives the full trip out of EMF, through the metamodel-agnostic
 * operation / wire layer (as a plain literal-name {@code String} — the core stays EMF-free), and back
 * into a live EMF model as the {@code EEnumLiteral} again. This is the enum support the real Gutenberg
 * library model needs (categories are edited and synced), added at the EMF boundary via {@link EmfEnums}.
 */
class EnumRoundTripTest {

    @Test
    void bookCategoryEnumSurvivesTheRoundTrip() throws Exception {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet();
        URI ecoreUri = URI.createFileURI(Path.of(getClass().getResource("/models/library220.ecore").toURI())
                .toAbsolutePath().toString());
        EPackage pkg = mapper.loadMetamodel(rs, ecoreUri).get(0);
        EClass bookClass = (EClass) pkg.getEClassifier("Book");
        EEnum category = (EEnum) pkg.getEClassifier("BookCategory");

        XMIResource model = (XMIResource) rs.createResource(URI.createURI("in.library"));
        EObject book = EcoreUtil.create(bookClass);
        model.setID(book, "b0");
        book.eSet(bookClass.getEStructuralFeature("title"), "Dune");
        book.eSet(bookClass.getEStructuralFeature("category"),
                category.getEEnumLiteral("ScienceFiction").getInstance());
        model.getContents().add(book);

        // Out of EMF: the enum is stored as its literal name, a plain String.
        Project project = mapper.toProject(model);
        Object stored = project.element(ModelElementId.fromString("b0")).getAttribute("category");
        assertEquals("ScienceFiction", stored);
        assertInstanceOf(String.class, stored, "the operation layer must be EMF-free — a String, not an Enumerator");

        // Through the wire codec unchanged (it is just a String now).
        AttributeOperation op = new AttributeOperation(ModelElementId.fromString("b0"), "category", null, stored);
        AttributeOperation wired = (AttributeOperation) WireCodec.decodeOpBinary(WireCodec.encodeOpBinary(op));
        assertEquals("ScienceFiction", wired.newValue());

        // Back into EMF: the name is reconstructed to the EEnumLiteral instance.
        ResourceSet rs2 = mapper.newResourceSet(pkg);
        XMIResource back = mapper.toResource(project, pkg, rs2, URI.createURI("out.library"));
        EObject book2 = back.getEObject("b0");
        Object emfValue = book2.eGet(book2.eClass().getEStructuralFeature("category"));
        assertInstanceOf(Enumerator.class, emfValue, "an enum feature must hold an EEnumLiteral, not a String");
        assertEquals("ScienceFiction", ((Enumerator) emfValue).getName());
    }
}
