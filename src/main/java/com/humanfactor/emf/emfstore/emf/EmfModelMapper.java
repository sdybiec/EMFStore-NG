package com.humanfactor.emf.emfstore.emf;

import com.humanfactor.emf.emfstore.model.InMemoryProject;
import com.humanfactor.emf.emfstore.model.ModelElement;
import com.humanfactor.emf.emfstore.model.ModelElementId;
import com.humanfactor.emf.emfstore.model.Project;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceFactoryImpl;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The foundational EMF binding (spec §4.1, §6.1): bridges a real EMF {@link Resource}
 * (EObjects, XMI) and the repository's metamodel-agnostic {@link Project} graph.
 *
 * <p>This is the share/checkout boundary — an EMF model is mapped <b>into</b> a
 * {@code Project} to be versioned/operated on, and a {@code Project} state is mapped
 * <b>back</b> to EMF for the client. Each {@code EObject}'s XMI id is used as its stable
 * {@link ModelElementId}, so identity survives the round trip. Operations continue to run
 * on the metamodel-agnostic {@code Project}; only this class touches EMF.
 */
public final class EmfModelMapper {

    /** A ResourceSet configured for XMI and the given metamodels. */
    public ResourceSet newResourceSet(EPackage... metamodels) {
        ResourceSet rs = new ResourceSetImpl();
        rs.getResourceFactoryRegistry().getExtensionToFactoryMap()
                .put(Resource.Factory.Registry.DEFAULT_EXTENSION, new XMIResourceFactoryImpl());
        for (EPackage metamodel : metamodels) {
            rs.getPackageRegistry().put(metamodel.getNsURI(), metamodel);
        }
        return rs;
    }

    // ---- EMF Resource -> Project ----------------------------------------------

    /** Reads an EMF resource into a fresh {@link Project} (elements keyed by XMI id). */
    public Project toProject(XMIResource resource) {
        InMemoryProject project = new InMemoryProject();
        Map<EObject, ModelElementId> ids = new IdentityHashMap<>();

        // Pass 1: create an element per EObject with its attributes.
        resource.getAllContents().forEachRemaining(eo -> {
            ModelElementId id = idOf(resource, (EObject) eo);
            ids.put((EObject) eo, id);
            ModelElement element = new ModelElement(id, ((EObject) eo).eClass().getName());
            for (EAttribute attribute : ((EObject) eo).eClass().getEAllAttributes()) {
                if (((EObject) eo).eIsSet(attribute) && !attribute.isMany()) {
                    element.setAttribute(attribute.getName(), ((EObject) eo).eGet(attribute));
                }
            }
            project.addElement(element);
        });

        // Pass 2: wire references now that every target has an id.
        resource.getAllContents().forEachRemaining(eo -> {
            ModelElement element = project.element(ids.get(eo));
            for (EReference reference : ((EObject) eo).eClass().getEAllReferences()) {
                Object value = ((EObject) eo).eGet(reference);
                if (reference.isMany()) {
                    for (Object target : (List<?>) value) {
                        ModelElementId targetId = ids.get(target);
                        if (targetId != null) {
                            element.references(reference.getName()).add(targetId);
                        }
                    }
                } else if (value != null) {
                    ModelElementId targetId = ids.get(value);
                    if (targetId != null) {
                        element.references(reference.getName()).add(targetId);
                    }
                }
            }
        });
        return project;
    }

    // ---- Project -> EMF Resource ----------------------------------------------

    /** Materializes a {@link Project} state as an EMF resource under the given metamodel. */
    public XMIResource toResource(Project project, EPackage metamodel, ResourceSet resourceSet, URI uri) {
        XMIResource resource = (XMIResource) resourceSet.createResource(uri);
        Map<ModelElementId, EObject> objects = new LinkedHashMap<>();

        // Pass 1: create EObjects + set attributes.
        for (ModelElementId id : project.elementIds()) {
            ModelElement element = project.element(id);
            EClass eClass = (EClass) metamodel.getEClassifier(element.type());
            if (eClass == null) {
                throw new IllegalArgumentException("no EClass '" + element.type() + "' in " + metamodel.getNsURI());
            }
            EObject eo = EcoreUtil.create(eClass);
            resource.setID(eo, id.value());
            objects.put(id, eo);
            for (Map.Entry<String, Object> attr : element.attributes().entrySet()) {
                EStructuralFeature feature = eClass.getEStructuralFeature(attr.getKey());
                if (feature instanceof EAttribute && !feature.isMany()) {
                    eo.eSet(feature, attr.getValue());
                }
            }
        }

        // Pass 2: wire references and collect which objects are contained.
        Map<EObject, Boolean> contained = new IdentityHashMap<>();
        for (ModelElementId id : project.elementIds()) {
            EObject eo = objects.get(id);
            for (Map.Entry<String, List<ModelElementId>> ref : project.element(id).allReferences().entrySet()) {
                EStructuralFeature feature = eo.eClass().getEStructuralFeature(ref.getKey());
                if (!(feature instanceof EReference reference)) {
                    continue;
                }
                for (ModelElementId targetId : ref.getValue()) {
                    EObject target = objects.get(targetId);
                    if (target == null) {
                        continue;
                    }
                    if (reference.isMany()) {
                        @SuppressWarnings("unchecked")
                        List<EObject> list = (List<EObject>) eo.eGet(reference);
                        list.add(target);
                    } else {
                        eo.eSet(reference, target);
                    }
                    if (reference.isContainment()) {
                        contained.put(target, Boolean.TRUE);
                    }
                }
            }
        }

        // Roots (not contained anywhere) become resource contents.
        for (EObject eo : objects.values()) {
            if (!contained.containsKey(eo)) {
                resource.getContents().add(eo);
            }
        }
        return resource;
    }

    // ---- XMI serialization -----------------------------------------------------

    /** Serializes a resource to an XMI string. */
    public String toXmi(XMIResource resource) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            resource.save(out, Map.of());
            return out.toString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot serialize XMI", e);
        }
    }

    /** Loads an XMI string into a new resource in the given resource set. */
    public XMIResource loadXmi(ResourceSet resourceSet, URI uri, String xmi) {
        XMIResource resource = (XMIResource) resourceSet.createResource(uri);
        try {
            resource.load(new ByteArrayInputStream(xmi.getBytes(StandardCharsets.UTF_8)), Map.of());
            return resource;
        } catch (IOException e) {
            throw new UncheckedIOException("cannot load XMI", e);
        }
    }

    private static ModelElementId idOf(XMIResource resource, EObject eo) {
        String id = resource.getID(eo);
        if (id == null) {
            id = UUID.randomUUID().toString();
            resource.setID(eo, id);
        }
        return ModelElementId.fromString(id);
    }
}
