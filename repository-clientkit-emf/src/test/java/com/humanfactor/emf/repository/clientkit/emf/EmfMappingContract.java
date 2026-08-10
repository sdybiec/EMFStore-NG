package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.model.Project;
import java.util.List;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EEnumLiteral;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * The round-trip conformance contract for the client-kit EMF layer (ADR 0005, Option C). It maps a small but
 * non-trivial EMF model — a String and an int attribute, an {@code EEnum} attribute, and a many-valued containment
 * reference, with explicit XMI ids — into a versioned {@link Project} via {@link EmfModelMapper#toProject}, hands the
 * {@code Project} to an implementation-supplied {@link #roundTrip(Project)} (which stands in for however that client
 * moves a project from author to consumer — a pure in-process re-map, or a real share + checkout over the wire), then
 * materializes the result back to EMF via {@link EmfModelMapper#toResource} and asserts every mapped facet survived:
 * element ids, a scalar attribute, an int attribute, an enum literal, and the order and contents of a multi-valued
 * containment. Extend it once per way a client round-trips a project; both must preserve exactly the same facets, so
 * the in-process mapper and the over-the-wire checkout can never silently drift on what "versioning an EMF model"
 * keeps.
 */
public abstract class EmfMappingContract {

    /**
     * Move {@code mapped} — a {@link Project} produced by {@link EmfModelMapper#toProject} — from author to consumer
     * and return the {@code Project} the consumer would materialize from. In-process this can be a re-map; over a
     * server it is a share followed by a checkout.
     */
    protected abstract Project roundTrip(Project mapped);

    /** The metamodel {@link #model()} is an instance of; also used to materialize the round-tripped project. */
    protected final EPackage metamodel() {
        return SHOP;
    }

    private static final EcoreFactory EF = EcoreFactory.eINSTANCE;
    private static final EPackage SHOP = shopMetamodel();

    /** package {@code shop}: {@code Widget(name, count, color: Color[RED,GREEN,BLUE], parts: Part[*])}, {@code Part(label)}. */
    private static EPackage shopMetamodel() {
        EPackage pkg = EF.createEPackage();
        pkg.setName("shop");
        pkg.setNsPrefix("shop");
        pkg.setNsURI("http://example.com/shop");

        EEnum color = EF.createEEnum();
        color.setName("Color");
        color.getELiterals().add(literal("RED", 0));
        color.getELiterals().add(literal("GREEN", 1));
        color.getELiterals().add(literal("BLUE", 2));
        pkg.getEClassifiers().add(color);

        EClass part = EF.createEClass();
        part.setName("Part");
        part.getEStructuralFeatures().add(attribute("label", EcorePackage.Literals.ESTRING));
        pkg.getEClassifiers().add(part);

        EClass widget = EF.createEClass();
        widget.setName("Widget");
        widget.getEStructuralFeatures().add(attribute("name", EcorePackage.Literals.ESTRING));
        widget.getEStructuralFeatures().add(attribute("count", EcorePackage.Literals.EINT));
        widget.getEStructuralFeatures().add(attribute("color", color));
        EReference parts = EF.createEReference();
        parts.setName("parts");
        parts.setEType(part);
        parts.setContainment(true);
        parts.setUpperBound(-1);
        widget.getEStructuralFeatures().add(parts);
        pkg.getEClassifiers().add(widget);
        return pkg;
    }

    private static EEnumLiteral literal(String name, int value) {
        EEnumLiteral l = EF.createEEnumLiteral();
        l.setName(name);
        l.setValue(value);
        return l;
    }

    private static EAttribute attribute(String name, org.eclipse.emf.ecore.EClassifier type) {
        EAttribute a = EF.createEAttribute();
        a.setName(name);
        a.setEType(type);
        return a;
    }

    private EClass widgetClass() {
        return (EClass) metamodel().getEClassifier("Widget");
    }

    private EAttribute feature(String owner, String name) {
        return (EAttribute) ((EClass) metamodel().getEClassifier(owner)).getEStructuralFeature(name);
    }

    private EReference partsRef() {
        return (EReference) widgetClass().getEStructuralFeature("parts");
    }

    /** A {@code Widget} named "Anvil", count 3, colour GREEN, with two ordered parts ("head", "handle"). */
    private Project model() {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet(metamodel());
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("shop.xmi"));

        EObject widget = EcoreUtil.create(widgetClass());
        widget.eSet(feature("Widget", "name"), "Anvil");
        widget.eSet(feature("Widget", "count"), 3);
        widget.eSet(feature("Widget", "color"), ((EEnum) metamodel().getEClassifier("Color")).getEEnumLiteral("GREEN"));

        EClass partClass = (EClass) metamodel().getEClassifier("Part");
        EObject head = EcoreUtil.create(partClass);
        head.eSet(feature("Part", "label"), "head");
        EObject handle = EcoreUtil.create(partClass);
        handle.eSet(feature("Part", "label"), "handle");
        @SuppressWarnings("unchecked")
        EList<EObject> parts = (EList<EObject>) widget.eGet(partsRef());
        parts.add(head);
        parts.add(handle);

        resource.getContents().add(widget);
        resource.setID(widget, "widget-1");
        resource.setID(head, "part-1");
        resource.setID(handle, "part-2");
        return mapper.toProject(resource);
    }

    private XMIResource materialize(Project project) {
        EmfModelMapper mapper = new EmfModelMapper();
        return mapper.toResource(project, metamodel(), mapper.newResourceSet(metamodel()),
                URI.createURI("shop-out.xmi"));
    }

    @Test
    void elementIdsSurviveTheRoundTrip() {
        XMIResource out = materialize(roundTrip(model()));
        assertNotNull(out.getEObject("widget-1"), "the widget id round-trips");
        assertNotNull(out.getEObject("part-1"), "a contained element's id round-trips");
        assertNotNull(out.getEObject("part-2"), "a contained element's id round-trips");
    }

    @Test
    void scalarAttributesSurviveTheRoundTrip() {
        EObject widget = materialize(roundTrip(model())).getEObject("widget-1");
        assertEquals("Anvil", widget.eGet(feature("Widget", "name")), "the String attribute round-trips");
        assertEquals(3, widget.eGet(feature("Widget", "count")), "the int attribute round-trips");
    }

    @Test
    void enumAttributesSurviveTheRoundTrip() {
        EObject widget = materialize(roundTrip(model())).getEObject("widget-1");
        EEnumLiteral color = (EEnumLiteral) widget.eGet(feature("Widget", "color"));
        assertEquals("GREEN", color.getName(), "the enum literal round-trips");
    }

    @Test
    void multiValuedContainmentSurvivesTheRoundTrip() {
        EObject widget = materialize(roundTrip(model())).getEObject("widget-1");
        @SuppressWarnings("unchecked")
        EList<EObject> parts = (EList<EObject>) widget.eGet(partsRef());
        assertEquals(2, parts.size(), "both contained parts round-trip");
        List<Object> labels = parts.stream().map(p -> p.eGet(feature("Part", "label"))).toList();
        assertEquals(List.of("head", "handle"), labels, "containment order and contents round-trip");
    }
}
