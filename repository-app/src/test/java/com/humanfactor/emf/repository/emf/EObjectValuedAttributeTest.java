package com.humanfactor.emf.repository.emf;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.transport.WireCodec;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EFactory;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.impl.EFactoryImpl;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An {@code EObject}-valued attribute via a custom {@link EDataType} (spec §4.1). {@code Marker.where} is typed
 * by {@code PointValue}, a datatype whose instance class is {@link EObject}; the metamodel's factory serializes
 * such a value to/from a string ({@code EFactory.convertToString}/{@code createFromString}). The value therefore
 * travels through the metamodel-agnostic operation / wire layer as a plain {@link String} — never a
 * class-shape-coupled Java-serialization escape — and returns into a live model as an {@code EObject} again. A
 * datatype-valued attribute holds its value <em>by data</em>, so the {@code Point} never becomes a standalone
 * element.
 */
class EObjectValuedAttributeTest {

    private final EmfModelMapper mapper = new EmfModelMapper();

    private EPackage pkg;
    private EClass markerClass;
    private EClass pointClass;
    private EAttribute label;
    private EDataType pointValue;

    @BeforeEach
    void setUp() {
        pkg = buildMetamodel();
    }

    private EPackage buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage p = f.createEPackage();
        p.setName("geo");
        p.setNsURI("http://example.org/geo-eobject-attr");
        p.setNsPrefix("geo");

        // The value type: a Point EObject carrying one String, held by data (not by reference).
        pointClass = f.createEClass();
        pointClass.setName("Point");
        label = f.createEAttribute();
        label.setName("label");
        label.setEType(EcorePackage.Literals.ESTRING);
        pointClass.getEStructuralFeatures().add(label);

        // A custom datatype whose instance class is EObject — its values are Point EObjects.
        pointValue = f.createEDataType();
        pointValue.setName("PointValue");
        pointValue.setInstanceClassName("org.eclipse.emf.ecore.EObject");

        markerClass = f.createEClass();
        markerClass.setName("Marker");
        EAttribute where = f.createEAttribute();
        where.setName("where");
        where.setEType(pointValue);
        markerClass.getEStructuralFeatures().add(where);

        p.getEClassifiers().add(pointClass);
        p.getEClassifiers().add(pointValue);
        p.getEClassifiers().add(markerClass);

        // The metamodel's factory (de)serializes a PointValue as its Point's label string.
        EFactory factory = new EFactoryImpl() {
            @Override
            public String convertToString(EDataType dataType, Object value) {
                if (dataType == pointValue) {
                    return value == null ? null : (String) ((EObject) value).eGet(label);
                }
                return super.convertToString(dataType, value);
            }

            @Override
            public Object createFromString(EDataType dataType, String literal) {
                if (dataType == pointValue) {
                    EObject point = EcoreUtil.create(pointClass);
                    point.eSet(label, literal);
                    return point;
                }
                return super.createFromString(dataType, literal);
            }
        };
        p.setEFactoryInstance(factory);
        return p;
    }

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    private EObject newMarkerWith(String pointLabel) {
        EObject marker = EcoreUtil.create(markerClass);
        EObject point = EcoreUtil.create(pointClass);
        point.eSet(label, pointLabel);
        marker.eSet(markerClass.getEStructuralFeature("where"), point);
        return marker;
    }

    @Test
    void anEObjectValuedAttributeTravelsAsItsFactoryStringAndReturnsAsAnEObject() {
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("m.xmi"));
        EObject marker = newMarkerWith("home");
        resource.setID(marker, "m0");
        resource.getContents().add(marker);

        // Out of EMF: the value is stored as its factory string, a plain String — and the Point is NOT an element.
        Project project = mapper.toProject(resource);
        assertEquals(1, count(project.elementIds()), "only Marker — a datatype value is data, not a contained element");
        Object stored = project.element(id("m0")).getAttribute("where");
        assertEquals("home", stored);
        assertInstanceOf(String.class, stored, "the operation layer must be EMF-free — a String, not an EObject");

        // Back to EMF: `where` is reconstructed as an EObject (a Point) carrying the same label.
        XMIResource rebuilt =
                mapper.toResource(project, pkg, mapper.newResourceSet(pkg), URI.createURI("r.xmi"));
        EObject marker2 = (EObject) rebuilt.getEObject("m0");
        Object where2 = marker2.eGet(marker2.eClass().getEStructuralFeature("where"));
        assertInstanceOf(EObject.class, where2, "a custom datatype value is reconstructed as its EObject");
        assertEquals("home", ((EObject) where2).eGet(label));
        assertEquals(project, mapper.toProject(rebuilt), "the project round-trips identically");
    }

    @Test
    void theValueSurvivesAnXmiRoundTripAndTheWireCodec() {
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("m.xmi"));
        EObject marker = newMarkerWith("dock");
        resource.setID(marker, "m0");
        resource.getContents().add(marker);

        Project original = mapper.toProject(resource);
        String xmi = mapper.toXmi(resource);
        assertTrue(xmi.contains("where=\"dock\""), "the datatype value is serialized inline as its factory string");
        XMIResource reloaded = mapper.loadXmi(mapper.newResourceSet(pkg), URI.createURI("m.xmi"), xmi);
        assertEquals(original, mapper.toProject(reloaded));

        // As a String it rides the wire and compact-binary op forms unchanged.
        AttributeOperation op = new AttributeOperation(id("m0"), "where", null, "dock");
        assertEquals(op, WireCodec.decodeOp(WireCodec.encodeOp(op)));
        assertEquals(op, WireCodec.decodeOpBinary(WireCodec.encodeOpBinary(op)));
    }

    @Test
    void aLiveEditIsRecordedAsAStringValuedAttributeOperation() {
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("live.xmi"));
        ProjectSpace ps = new ProjectSpace("p", new InMemoryProject());
        new NotificationChangeRecorder(resource).install(ps);

        EObject marker = EcoreUtil.create(markerClass);
        resource.getContents().add(marker);                              // Create(marker)
        EObject point = EcoreUtil.create(pointClass);
        point.eSet(label, "pier");
        marker.eSet(markerClass.getEStructuralFeature("where"), point);  // AttributeOperation null → "pier"

        AttributeOperation set = ps.pendingOperations().stream()
                .filter(o -> o instanceof AttributeOperation).map(o -> (AttributeOperation) o)
                .filter(a -> a.featureName().equals("where")).findFirst().orElseThrow();
        assertEquals("pier", set.newValue());
        assertInstanceOf(String.class, set.newValue(), "the recorded value is EMF-free");

        Project replayed = new InMemoryProject();
        for (AbstractOperation op : ps.pendingOperations()) {
            op.apply(replayed);
        }
        assertEquals(mapper.toProject(resource), replayed);
    }

    // ---- helpers ---------------------------------------------------------------

    private static int count(Iterable<ModelElementId> ids) {
        int n = 0;
        for (ModelElementId ignored : ids) {
            n++;
        }
        return n;
    }
}
