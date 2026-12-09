package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElementId;

import org.eclipse.emf.ecore.EAnnotation;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.FeatureMap;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * EMF {@code FeatureMap} support at the model boundary (spec §4.1). A <b>feature-map feature</b> is a
 * many-valued {@link EAttribute} typed by {@code EFeatureMapEntry} — the ordered storage behind an XSD group
 * (e.g. {@code Library.books}). Its value is a {@link FeatureMap}: an ordered list of {@code (member feature,
 * value)} entries, where a member feature (e.g. {@code borrowedBooks}) is one of the group's alternatives.
 *
 * <p>Each entry is carried as a {@link FeatureMapEntry} — the member feature's <b>name</b> plus a
 * {@link MapValue} cell (a datatype for an attribute member, or a reference to another element for a
 * reference/containment member). The <b>member view features</b> that also appear on the {@link EObject}
 * (the derived/transient/volatile siblings annotated {@code group=#…}) are <em>not</em> mapped separately —
 * they are read-through views of the group's storage, so mapping the group feature captures everything.
 *
 * <p>Out of scope (a documented non-goal): XML <em>mixed content</em> feature maps, whose entries use the
 * synthetic {@code text()}/{@code comment()}/{@code cDATA()} pseudo-features rather than model features.
 */
public final class EmfFeatureMaps {

    private static final String FEATURE_MAP_ENTRY = "org.eclipse.emf.ecore.util.FeatureMap$Entry";
    private static final String EXTENDED_METADATA = "http:///org/eclipse/emf/ecore/util/ExtendedMetaData";

    private EmfFeatureMaps() {
    }

    /** True if {@code f} is a feature-map feature (the {@code EFeatureMapEntry}-typed group storage). */
    public static boolean isFeatureMapFeature(EStructuralFeature f) {
        return f instanceof EAttribute && f.isMany()
                && f.getEType() != null
                && FEATURE_MAP_ENTRY.equals(f.getEType().getInstanceClassName());
    }

    /** True if {@code f} is a derived member <em>view</em> of a feature-map group (skip it — the group carries it). */
    public static boolean isFeatureMapMember(EStructuralFeature f) {
        EAnnotation a = f.getEAnnotation(EXTENDED_METADATA);
        return a != null && a.getDetails().containsKey("group");
    }

    /** Reads {@code owner}'s FeatureMap for {@code fmFeature} into an ordered entry list; ids via {@code idFn}. */
    static List<FeatureMapEntry> read(EObject owner, EAttribute fmFeature,
                                      Function<EObject, ModelElementId> idFn) {
        List<FeatureMapEntry> out = new ArrayList<>();
        FeatureMap featureMap = (FeatureMap) owner.eGet(fmFeature);
        for (FeatureMap.Entry entry : featureMap) {
            EStructuralFeature member = entry.getEStructuralFeature();
            out.add(new FeatureMapEntry(member.getName(), cellOf(member, entry.getValue(), idFn)));
        }
        return out;
    }

    /** Appends one entry to {@code owner}'s FeatureMap (a no-op when its reference value cannot be resolved). */
    static void add(EObject owner, EAttribute fmFeature, int index, FeatureMapEntry entry,
                    Function<ModelElementId, EObject> resolver) {
        FeatureMap featureMap = (FeatureMap) owner.eGet(fmFeature);
        EStructuralFeature member = memberFeature(owner, entry.feature());
        if (member == null) {
            return; // unknown member feature → skip, robustly
        }
        Object value;
        if (entry.isReference()) {
            value = resolver.apply(entry.value().reference());
            if (value == null) {
                return; // dangling reference value → skip, robustly
            }
        } else {
            value = EmfEnums.toEmf(member, entry.value().datatype());
        }
        if (member.isUnique() && holds(featureMap, member, value)) {
            // A unique member cannot hold a value twice, and EMF says so by throwing. The merge no longer composes such
            // an add, but a head may carry one — recorded before the flag that lets the merge see it, or by a client
            // that does not set it — and receiving it must not fail the update. The same choice ManyReferenceList makes
            // for a unique reference: an add of a present value has nothing to do.
            return;
        }
        int at = Math.min(Math.max(index, 0), featureMap.size());
        featureMap.add(at, member, value);
    }

    /** Whether {@code featureMap} already holds {@code value} under {@code member}. */
    private static boolean holds(FeatureMap featureMap, EStructuralFeature member, Object value) {
        for (FeatureMap.Entry e : featureMap) {
            if (e.getEStructuralFeature() == member && java.util.Objects.equals(e.getValue(), value)) {
                return true;
            }
        }
        return false;
    }

    /** Removes the entry at {@code index} from {@code owner}'s FeatureMap (bounds-checked). */
    static void removeAt(EObject owner, EAttribute fmFeature, int index) {
        FeatureMap featureMap = (FeatureMap) owner.eGet(fmFeature);
        if (index >= 0 && index < featureMap.size()) {
            featureMap.remove(index);
        }
    }

    /** The member feature {@code entry} names, resolved on {@code owner}'s class (or {@code null} if unknown). */
    static EStructuralFeature memberFeature(EObject owner, String name) {
        return owner.eClass().getEStructuralFeature(name);
    }

    /** True if the given member feature contains its value (so a value element is not also a resource root). */
    static boolean isContainmentMember(EStructuralFeature member) {
        return member instanceof EReference ref && ref.isContainment();
    }

    /** A {@link FeatureMapEntry} for one live {@link FeatureMap.Entry}. */
    static FeatureMapEntry entryOf(FeatureMap.Entry entry, Function<EObject, ModelElementId> idFn) {
        EStructuralFeature member = entry.getEStructuralFeature();
        return new FeatureMapEntry(member.getName(), cellOf(member, entry.getValue(), idFn));
    }

    /** A {@link MapValue} cell for a raw member value: a reference id for an EObject, else a datatype. */
    private static MapValue cellOf(EStructuralFeature member, Object value,
                                   Function<EObject, ModelElementId> idFn) {
        if (member instanceof EReference && value instanceof EObject target) {
            return MapValue.ref(idFn.apply(target));
        }
        return MapValue.datatype(EmfEnums.toStorable(member, value));
    }
}
