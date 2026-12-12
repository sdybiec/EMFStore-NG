package com.humanfactor.emf.repository.clientkit.emf;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.xmi.XMIResource;

import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.FeatureTouch;

/**
 * One element of a live EMF model that the local edits and the server's newer versions both changed, in EMF terms:
 * the element, whether the other side deleted it, and, for each feature both sides wrote, the value here and the
 * value at the server head.
 *
 * <p>An element whose {@code features} is empty was changed by both sides in different features, or as a whole on
 * one side (a deletion, a move) and in a feature on the other. A value the other side holds is converted as the model
 * mapper converts it: an attribute to its EMF value (the feature's default when unset), a reference to the objects
 * this model holds under the same ids, leaving out any it does not hold, because the other side created them. Map
 * and feature-map features report {@code null} as the other side's value, since there is no EMF form of one without
 * its owner.
 *
 * @param element       the element, as this model holds it
 * @param deletedByThem whether the server head no longer holds the element
 * @param features      the features both sides wrote, in the order the local edits first wrote them
 */
public record EmfConflict(EObject element, boolean deletedByThem, List<Feature> features) {

    public EmfConflict {
        Objects.requireNonNull(element, "element");
        features = List.copyOf(features);
    }

    /**
     * A feature of {@link EmfConflict#element()} both sides wrote.
     *
     * @param feature the feature
     * @param mine    its value in this model: the object {@code eGet} returns, or an unmodifiable copy of a list
     * @param theirs  its value at the server head, as described on {@link EmfConflict}
     */
    public record Feature(EStructuralFeature feature, Object mine, Object theirs) {
    }

    /**
     * The conflicts of a {@link com.humanfactor.emf.repository.client.ConflictPreview}'s decisions, against the live
     * model in {@code resource}, one per element the local operations of a decision write; an element several
     * decisions name appears once. Reads the model, so it belongs on the model's thread.
     */
    public static List<EmfConflict> of(List<Decision> decisions, Project theirs, XMIResource resource) {
        Map<String, Set<String>> localFeatures = new LinkedHashMap<>();
        Set<FeatureTouch> incoming = new LinkedHashSet<>();
        for (Decision decision : decisions) {
            for (AbstractOperation op : decision.localOperations()) {
                for (FeatureTouch touch : op.involvedFeatures()) {
                    Set<String> features = localFeatures.computeIfAbsent(touch.element().value(),
                            k -> new LinkedHashSet<>());
                    if (!touch.isWholeElement()) {
                        features.add(touch.feature());
                    }
                }
            }
            for (AbstractOperation op : decision.incomingOperations()) {
                incoming.addAll(op.involvedFeatures());
            }
        }
        List<EmfConflict> out = new ArrayList<>();
        for (Map.Entry<String, Set<String>> entry : localFeatures.entrySet()) {
            EObject eo = held(resource, entry.getKey());
            if (eo == null) {
                continue; // deleted here: nothing of it to show or keep
            }
            ModelElementId id = ModelElementId.fromString(entry.getKey());
            ModelElement theirElement = theirs.contains(id) ? theirs.element(id) : null;
            List<Feature> features = new ArrayList<>();
            if (theirElement != null) {
                boolean wholeThere = incoming.contains(FeatureTouch.wholeElement(id));
                for (String name : entry.getValue()) {
                    EStructuralFeature feature = eo.eClass().getEStructuralFeature(name);
                    if (feature != null && (wholeThere || incoming.contains(FeatureTouch.of(id, name)))) {
                        features.add(new Feature(feature, mine(eo, feature), theirs(feature, theirElement, resource)));
                    }
                }
            }
            out.add(new EmfConflict(eo, theirElement == null, features));
        }
        return out;
    }

    /** The object {@code resource} holds under {@code id}; not one it detached, whose id it still remembers. */
    private static EObject held(XMIResource resource, String id) {
        EObject eo = resource.getEObject(id);
        return eo != null && eo.eResource() == resource ? eo : null;
    }

    private static Object mine(EObject eo, EStructuralFeature feature) {
        Object value = eo.eGet(feature);
        return value instanceof List<?> list ? Collections.unmodifiableList(new ArrayList<>(list)) : value;
    }

    private static Object theirs(EStructuralFeature feature, ModelElement element, XMIResource resource) {
        String name = feature.getName();
        if (EmfMaps.isMapFeature(feature) || EmfFeatureMaps.isFeatureMapFeature(feature)
                || EmfFeatureMaps.isFeatureMapMember(feature)) {
            return null;
        }
        if (feature instanceof EAttribute) {
            if (feature.isMany()) {
                List<Object> values = new ArrayList<>();
                for (Object value : element.attributeValues(name)) {
                    values.add(EmfEnums.toEmf(feature, value));
                }
                return Collections.unmodifiableList(values);
            }
            Object value = element.getAttribute(name);
            return value == null ? feature.getDefaultValue() : EmfEnums.toEmf(feature, value);
        }
        if (feature instanceof EReference) {
            List<EObject> targets = new ArrayList<>();
            for (ModelElementId target : element.references(name)) {
                EObject eo = held(resource, target.value());
                if (eo != null) {
                    targets.add(eo);
                }
            }
            return feature.isMany() ? Collections.unmodifiableList(targets) : (targets.isEmpty() ? null : targets.get(0));
        }
        return null;
    }
}
