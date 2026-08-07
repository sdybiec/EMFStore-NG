package com.humanfactor.emf.repository.emf;

import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElementId;

import org.eclipse.emf.common.util.EMap;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * EMF {@code EMap} support at the model boundary (spec §4.1). A <b>map-valued feature</b> is an
 * {@link EReference} that is many-valued and whose entry type is a {@code Map.Entry} {@link EClass}
 * (a {@code key} feature and a {@code value} feature) — e.g. {@code EStringToStringMapEntry}. EMF
 * surfaces its value as an {@link EMap}.
 *
 * <p>An entry's <b>key</b> is a datatype value; its <b>value</b> is a {@link MapValue} cell — a
 * datatype, or (when the entry's {@code value} feature is a reference/containment) another element.
 * EObject-<em>keyed</em> maps are a documented non-goal: such a key is carried as its element id
 * string, which stores and versions but does not round-trip back to the same EObject.
 */
final class EmfMaps {

    private static final String MAP_ENTRY = "java.util.Map$Entry";

    private EmfMaps() {
    }

    /** True if {@code f} is a map-valued feature (an EMap). */
    static boolean isMapFeature(EStructuralFeature f) {
        if (!(f instanceof EReference r) || !r.isMany()) {
            return false;
        }
        EClass entry = r.getEReferenceType();
        return entry != null && MAP_ENTRY.equals(entry.getInstanceClassName());
    }

    /** True if {@code eo} is itself a map entry — represented as a cell on its owner, not a standalone element. */
    static boolean isMapEntry(EObject eo) {
        return MAP_ENTRY.equals(eo.eClass().getInstanceClassName());
    }

    static EStructuralFeature keyFeature(EReference mapFeature) {
        return mapFeature.getEReferenceType().getEStructuralFeature("key");
    }

    static EStructuralFeature valueFeature(EReference mapFeature) {
        return mapFeature.getEReferenceType().getEStructuralFeature("value");
    }

    /** True if the map's values are contained (so a value element is not also a resource root). */
    static boolean hasContainmentValue(EReference mapFeature) {
        return valueFeature(mapFeature) instanceof EReference vref && vref.isContainment();
    }

    /** Reads {@code owner}'s EMap for {@code mapFeature} into a plain (key → cell) map; ids via {@code idFn}. */
    static Map<Object, MapValue> read(EObject owner, EReference mapFeature,
                                      Function<EObject, ModelElementId> idFn) {
        Map<Object, MapValue> out = new LinkedHashMap<>();
        EMap<?, ?> emap = (EMap<?, ?>) owner.eGet(mapFeature);
        EStructuralFeature kf = keyFeature(mapFeature);
        for (Map.Entry<?, ?> entry : emap) {
            out.put(storableKey(kf, entry.getKey(), idFn), cellOf(mapFeature, entry.getValue(), idFn));
        }
        return out;
    }

    /** Puts one cell into {@code owner}'s EMap (a no-op when a reference value cannot be resolved). */
    static void put(EObject owner, EReference mapFeature, Object key, MapValue cell,
                    Function<ModelElementId, EObject> resolver) {
        @SuppressWarnings("unchecked")
        EMap<Object, Object> emap = (EMap<Object, Object>) owner.eGet(mapFeature);
        Object emfKey = EmfEnums.toEmf(keyFeature(mapFeature), key);
        Object emfValue;
        if (cell.isReference()) {
            emfValue = resolver.apply(cell.reference());
            if (emfValue == null) {
                return; // dangling reference value → skip, robustly
            }
        } else {
            emfValue = EmfEnums.toEmf(valueFeature(mapFeature), cell.datatype());
        }
        emap.put(emfKey, emfValue);
    }

    /** Removes one key from {@code owner}'s EMap. */
    static void removeKey(EObject owner, EReference mapFeature, Object key) {
        @SuppressWarnings("unchecked")
        EMap<Object, Object> emap = (EMap<Object, Object>) owner.eGet(mapFeature);
        emap.removeKey(EmfEnums.toEmf(keyFeature(mapFeature), key));
    }

    /** The storable key of one map-entry EObject. */
    static Object keyOf(EReference mapFeature, EObject entry, Function<EObject, ModelElementId> idFn) {
        return storableKey(keyFeature(mapFeature), entry.eGet(keyFeature(mapFeature)), idFn);
    }

    /** A {@link MapValue} cell for a raw EMF value under {@code mapFeature}'s value feature. */
    static MapValue cellOf(EReference mapFeature, Object rawValue, Function<EObject, ModelElementId> idFn) {
        EStructuralFeature vf = valueFeature(mapFeature);
        if (vf instanceof EReference && rawValue instanceof EObject value) {
            return MapValue.ref(idFn.apply(value));
        }
        return MapValue.datatype(EmfEnums.toStorable(vf, rawValue));
    }

    /** A datatype key passes through enum conversion; an EObject key (non-goal) becomes its id string. */
    private static Object storableKey(EStructuralFeature keyFeature, Object rawKey,
                                      Function<EObject, ModelElementId> idFn) {
        if (keyFeature instanceof EReference && rawKey instanceof EObject key) {
            return idFn.apply(key).value();
        }
        return EmfEnums.toStorable(keyFeature, rawKey);
    }
}
