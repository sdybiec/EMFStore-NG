package com.humanfactor.emf.repository.emf;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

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
import org.eclipse.emf.ecore.xmi.impl.EcoreResourceFactoryImpl;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceFactoryImpl;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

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

    /** A ResourceSet configured for XMI instances, {@code .ecore} metamodels, and the given metamodels. */
    public ResourceSet newResourceSet(EPackage... metamodels) {
        ResourceSet rs = new ResourceSetImpl();
        Map<String, Object> factories = rs.getResourceFactoryRegistry().getExtensionToFactoryMap();
        factories.put(Resource.Factory.Registry.DEFAULT_EXTENSION, new XMIResourceFactoryImpl());
        factories.put("ecore", new EcoreResourceFactoryImpl()); // so an .ecore metamodel can be loaded too
        for (EPackage metamodel : metamodels) {
            rs.getPackageRegistry().put(metamodel.getNsURI(), metamodel);
        }
        return rs;
    }

    /**
     * Loads an {@code .ecore} metamodel, registers every {@link EPackage} it defines by nsURI in the
     * resource set (so instances loaded into the same set resolve their types), and returns the roots.
     * The share/checkout methods still take an {@code EPackage}; this is the file-based way to obtain one.
     */
    public List<EPackage> loadMetamodel(ResourceSet resourceSet, URI ecoreUri) {
        Resource resource = resourceSet.getResource(ecoreUri, true);
        List<EPackage> packages = new ArrayList<>();
        for (EObject root : resource.getContents()) {
            if (root instanceof EPackage ePackage) {
                // Register this package and every metamodel it references (e.g. the external Person
                // package a Library reaches through `patrons`), so instances resolve their types.
                for (EPackage reachable : EmfTypes.reachable(ePackage)) {
                    resourceSet.getPackageRegistry().put(reachable.getNsURI(), reachable);
                }
                packages.add(ePackage);
            }
        }
        if (packages.isEmpty()) {
            throw new IllegalArgumentException("no EPackage found in " + ecoreUri);
        }
        return packages;
    }

    // ---- EMF Resource -> Project ----------------------------------------------

    /** Reads an EMF resource into a fresh {@link Project} (elements keyed by XMI id). */
    public Project toProject(XMIResource resource) {
        EmfElementIds ids = new EmfElementIds(resource);
        InMemoryProject project = new InMemoryProject();
        resource.getAllContents().forEachRemaining(eo -> project.addElement(toModelElement((EObject) eo, ids::of)));
        return project;
    }

    /**
     * Maps one {@link EObject} to a {@link ModelElement} (attributes + references by id),
     * resolving element ids through {@code idFn}. Shared by {@link #toProject} and the
     * notification recorder.
     */
    public static ModelElement toModelElement(EObject eo, Function<EObject, ModelElementId> idFn) {
        ModelElement element = ModelElement.create(idFn.apply(eo), eo.eClass().getName());
        for (EAttribute attribute : eo.eClass().getEAllAttributes()) {
            if (eo.eIsSet(attribute) && !attribute.isMany()) {
                element.setAttribute(attribute.getName(), EmfEnums.toStorable(attribute, eo.eGet(attribute)));
            }
        }
        for (EReference reference : eo.eClass().getEAllReferences()) {
            Object value = eo.eGet(reference);
            if (reference.isMany()) {
                for (Object target : (List<?>) value) {
                    element.references(reference.getName()).add(idFn.apply((EObject) target));
                }
            } else if (value != null) {
                element.references(reference.getName()).add(idFn.apply((EObject) value));
            }
        }
        return element;
    }

    // ---- Project -> EMF Resource ----------------------------------------------

    /** Materializes a {@link Project} state as an EMF resource under the given metamodel. */
    public XMIResource toResource(Project project, EPackage metamodel, ResourceSet resourceSet, URI uri) {
        XMIResource resource = (XMIResource) resourceSet.createResource(uri);
        Map<ModelElementId, EObject> objects = new LinkedHashMap<>();

        // Pass 1: create EObjects + set attributes.
        for (ModelElementId id : project.elementIds()) {
            ModelElement element = project.element(id);
            EClass eClass = EmfTypes.resolve(resourceSet, metamodel, element.type());
            if (eClass == null) {
                throw new IllegalArgumentException("no EClass '" + element.type() + "' reachable from "
                        + metamodel.getNsURI());
            }
            EObject eo = EcoreUtil.create(eClass);
            resource.setID(eo, id.value());
            objects.put(id, eo);
            for (Map.Entry<String, Object> attr : element.attributes().entrySet()) {
                EStructuralFeature feature = eClass.getEStructuralFeature(attr.getKey());
                if (feature instanceof EAttribute && !feature.isMany()) {
                    eo.eSet(feature, EmfEnums.toEmf(feature, attr.getValue()));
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

    /**
     * Loads an XMI instance from a file, streamed rather than buffered as a {@link String} — the path to
     * take for a large model (a big {@code .xmi} should not be read into a heap {@code String} first).
     */
    public XMIResource loadXmi(ResourceSet resourceSet, URI uri, Path xmiFile) {
        XMIResource resource = (XMIResource) resourceSet.createResource(uri);
        try (InputStream in = Files.newInputStream(xmiFile)) {
            resource.load(in, Map.of());
            return resource;
        } catch (IOException e) {
            throw new UncheckedIOException("cannot load XMI from " + xmiFile, e);
        }
    }
}
