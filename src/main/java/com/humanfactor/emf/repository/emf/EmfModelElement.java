package com.humanfactor.emf.repository.emf;

import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import java.util.AbstractList;
import java.util.AbstractMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A write-through {@link ModelElement} over an {@link EObject} (spec §4.1). Attribute and
 * reference edits modify the EMF model in place; {@link #references(String)} returns a
 * live {@code List<ModelElementId>} view that translates ids ⇄ {@code EObject}s.
 */
public final class EmfModelElement implements ModelElement {

    private final EObject eo;
    private final EmfProject project;

    EmfModelElement(EObject eo, EmfProject project) {
        this.eo = eo;
        this.project = project;
    }

    @Override
    public ModelElementId id() {
        return project.idOf(eo);
    }

    @Override
    public String type() {
        return eo.eClass().getName();
    }

    @Override
    public Object getAttribute(String feature) {
        EStructuralFeature f = eo.eClass().getEStructuralFeature(feature);
        return f instanceof EAttribute && !f.isMany() && eo.eIsSet(f) ? EmfEnums.toStorable(f, eo.eGet(f)) : null;
    }

    @Override
    public void setAttribute(String feature, Object value) {
        EStructuralFeature f = eo.eClass().getEStructuralFeature(feature);
        if (!(f instanceof EAttribute) || f.isMany()) {
            return;
        }
        if (value == null) {
            eo.eUnset(f);
        } else {
            eo.eSet(f, EmfEnums.toEmf(f, value));
        }
    }

    @Override
    public List<ModelElementId> references(String feature) {
        EStructuralFeature f = eo.eClass().getEStructuralFeature(feature);
        if (!(f instanceof EReference reference) || EmfMaps.isMapFeature(reference)) {
            return new java.util.ArrayList<>(); // unknown reference feature (or a map feature) → no-op view
        }
        return reference.isMany()
                ? new ManyReferenceList(eo, reference, project)
                : new SingleReferenceList(eo, reference, project);
    }

    @Override
    public Map<Object, MapValue> mapValues(String feature) {
        EStructuralFeature f = eo.eClass().getEStructuralFeature(feature);
        if (!EmfMaps.isMapFeature(f)) {
            return new LinkedHashMap<>(); // unknown / non-map feature → no-op view
        }
        return new LiveMapView(eo, (EReference) f, project);
    }

    @Override
    public Map<String, Object> attributes() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (EAttribute a : eo.eClass().getEAllAttributes()) {
            if (eo.eIsSet(a) && !a.isMany()) {
                out.put(a.getName(), EmfEnums.toStorable(a, eo.eGet(a)));
            }
        }
        return out;
    }

    @Override
    public Map<String, List<ModelElementId>> allReferences() {
        Map<String, List<ModelElementId>> out = new LinkedHashMap<>();
        for (EReference r : eo.eClass().getEAllReferences()) {
            if (EmfMaps.isMapFeature(r)) {
                continue; // map features are exposed through allMaps, not allReferences
            }
            List<ModelElementId> targets = references(r.getName());
            if (!targets.isEmpty()) {
                out.put(r.getName(), new java.util.ArrayList<>(targets));
            }
        }
        return out;
    }

    @Override
    public Map<String, Map<Object, MapValue>> allMaps() {
        Map<String, Map<Object, MapValue>> out = new LinkedHashMap<>();
        for (EReference r : eo.eClass().getEAllReferences()) {
            if (EmfMaps.isMapFeature(r)) {
                Map<Object, MapValue> view = mapValues(r.getName());
                if (!view.isEmpty()) {
                    out.put(r.getName(), view);
                }
            }
        }
        return out;
    }

    /** A deep copy is a detached, serializable in-memory snapshot (never aliases EMF). */
    @Override
    public ModelElement deepCopy() {
        return EmfModelMapper.toModelElement(eo, project::idOf);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ModelElement && deepCopy().equals(o);
    }

    @Override
    public int hashCode() {
        return deepCopy().hashCode();
    }

    @Override
    public String toString() {
        return "EmfModelElement(" + id() + ", type=" + type() + ")";
    }

    // ---- live reference-list views --------------------------------------------

    /** A live {@code List<ModelElementId>} over a many-valued EReference's {@code EList}. */
    private static final class ManyReferenceList extends AbstractList<ModelElementId> {
        private final EList<EObject> list;
        private final EmfProject project;

        ManyReferenceList(EObject eo, EReference reference, EmfProject project) {
            this.list = EmfProject.eList(eo, reference);
            this.project = project;
        }

        @Override
        public ModelElementId get(int index) {
            return project.idOf(list.get(index));
        }

        @Override
        public int size() {
            return list.size();
        }

        @Override
        public void add(int index, ModelElementId id) {
            EObject target = project.resolve(id);
            if (target != null) {
                list.add(index, target);
                modCount++;
            }
        }

        @Override
        public ModelElementId remove(int index) {
            EObject removed = list.remove(index);
            modCount++;
            return project.idOf(removed);
        }

        @Override
        public ModelElementId set(int index, ModelElementId id) {
            return project.idOf(list.set(index, project.resolve(id)));
        }
    }

    /**
     * A live {@code Map<Object, MapValue>} over a map-valued feature's {@link org.eclipse.emf.common.util.EMap}.
     * Reads snapshot the current entries; {@code put}/{@code remove} write through to the EMap.
     */
    private static final class LiveMapView extends AbstractMap<Object, MapValue> {
        private final EObject eo;
        private final EReference mapFeature;
        private final EmfProject project;

        LiveMapView(EObject eo, EReference mapFeature, EmfProject project) {
            this.eo = eo;
            this.mapFeature = mapFeature;
            this.project = project;
        }

        @Override
        public Set<Entry<Object, MapValue>> entrySet() {
            return EmfMaps.read(eo, mapFeature, project::idOf).entrySet();
        }

        @Override
        public MapValue put(Object key, MapValue value) {
            MapValue previous = get(key);
            EmfMaps.put(eo, mapFeature, key, value, project::resolve);
            return previous;
        }

        @Override
        public MapValue remove(Object key) {
            MapValue previous = get(key);
            EmfMaps.removeKey(eo, mapFeature, key, project::resolve);
            return previous;
        }
    }

    /** A live {@code List<ModelElementId>} of size 0/1 over a single-valued EReference. */
    private static final class SingleReferenceList extends AbstractList<ModelElementId> {
        private final EObject eo;
        private final EReference reference;
        private final EmfProject project;

        SingleReferenceList(EObject eo, EReference reference, EmfProject project) {
            this.eo = eo;
            this.reference = reference;
            this.project = project;
        }

        private EObject current() {
            return (EObject) eo.eGet(reference);
        }

        @Override
        public ModelElementId get(int index) {
            EObject value = current();
            if (index != 0 || value == null) {
                throw new IndexOutOfBoundsException(index);
            }
            return project.idOf(value);
        }

        @Override
        public int size() {
            return current() == null ? 0 : 1;
        }

        @Override
        public void add(int index, ModelElementId id) {
            EObject target = project.resolve(id);
            if (target != null) {
                eo.eSet(reference, target);
                modCount++;
            }
        }

        @Override
        public ModelElementId remove(int index) {
            EObject old = current();
            eo.eUnset(reference);
            modCount++;
            return old == null ? null : project.idOf(old);
        }

        @Override
        public ModelElementId set(int index, ModelElementId id) {
            EObject old = current();
            eo.eSet(reference, project.resolve(id));
            return old == null ? null : project.idOf(old);
        }
    }
}
