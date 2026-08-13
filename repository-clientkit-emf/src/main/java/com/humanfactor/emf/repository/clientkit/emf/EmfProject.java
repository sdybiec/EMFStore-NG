package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A write-through EMF-backed {@link Project} (spec §4.1, §6.1): the model lives in a real
 * EMF {@link XMIResource}, and operations apply directly to {@link EObject}s. There is no
 * in-memory mirror — {@link #element} returns an {@link EmfModelElement} whose mutators
 * (attribute set, reference add/remove/move) modify the EMF model in place.
 *
 * <p>{@link #copy()} returns a detached, serializable {@link InMemoryProject} snapshot, so
 * server-side version snapshots of EMF-backed projects remain serializable.
 */
public final class EmfProject implements Project {

    private final XMIResource resource;
    private final EPackage metamodel;
    private final EmfElementIds ids;
    private final Map<ModelElementId, EObject> byId = new LinkedHashMap<>();
    // Bumped only when byId's key set changes (see Project.structuralVersion). elementIds() derives from byId,
    // so this tracks exactly the mutations that would change a consumer's index of the id set.
    private long structuralVersion;

    public EmfProject(XMIResource resource, EPackage metamodel) {
        this.resource = resource;
        this.metamodel = metamodel;
        this.ids = new EmfElementIds(resource);
        resource.getAllContents().forEachRemaining(eo -> byId.put(ids.of((EObject) eo), (EObject) eo));
    }

    @Override
    public boolean contains(ModelElementId id) {
        return byId.containsKey(id);
    }

    @Override
    public ModelElement element(ModelElementId id) {
        EObject eo = byId.get(id);
        return eo == null ? null : new EmfModelElement(eo, this);
    }

    @Override
    public void addElement(ModelElement element) {
        EObject eo = byId.get(element.id());
        if (eo == null) {
            EClass eClass = EmfTypes.resolve(resource.getResourceSet(), metamodel, element.type());
            if (eClass == null) {
                throw new IllegalArgumentException("no EClass '" + element.type() + "' reachable from "
                        + metamodel.getNsURI());
            }
            eo = EcoreUtil.create(eClass);
            resource.setID(eo, element.id().value());
            byId.put(element.id(), eo);
            structuralVersion++; // a new id joined the project
            resource.getContents().add(eo); // a root until a containment reference re-parents it
        }
        for (Map.Entry<String, Object> attr : element.attributes().entrySet()) {
            EStructuralFeature f = eo.eClass().getEStructuralFeature(attr.getKey());
            if (f instanceof EAttribute && !f.isMany()) {
                eo.eSet(f, EmfEnums.toEmf(f, attr.getValue()));
            }
        }
        for (Map.Entry<String, List<ModelElementId>> ref : element.allReferences().entrySet()) {
            List<ModelElementId> live = new EmfModelElement(eo, this).references(ref.getKey());
            for (ModelElementId target : ref.getValue()) {
                if (byId.containsKey(target)) {
                    live.add(target);
                }
            }
        }
    }

    @Override
    public void removeElement(ModelElementId id) {
        EObject eo = byId.remove(id);
        if (eo != null) {
            structuralVersion++;
            EcoreUtil.remove(eo);
        }
    }

    @Override
    public Iterable<ModelElementId> elementIds() {
        return new ArrayList<>(byId.keySet());
    }

    @Override
    public long structuralVersion() {
        return structuralVersion;
    }

    @Override
    public Project copy() {
        InMemoryProject snapshot = new InMemoryProject();
        for (ModelElementId id : new ArrayList<>(byId.keySet())) {
            snapshot.addElement(element(id).deepCopy());
        }
        return snapshot;
    }

    // ---- used by EmfModelElement / adapters ------------------------------------

    ModelElementId idOf(EObject eo) {
        return ids.of(eo);
    }

    EObject resolve(ModelElementId id) {
        return byId.get(id);
    }

    @SuppressWarnings("unchecked")
    static EList<EObject> eList(EObject eo, EReference reference) {
        return (EList<EObject>) eo.eGet(reference);
    }
}
