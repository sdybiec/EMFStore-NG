package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureMapMoveOperation;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;
import com.humanfactor.emf.repository.operation.MAttributeMoveOperation;
import com.humanfactor.emf.repository.operation.MapOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MultiAttributeOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.util.FeatureMap;

import java.util.List;
import java.util.function.Consumer;

/**
 * Translates a single EMF {@link Notification} into the corresponding repository operations, emitting each to a
 * sink. Pure over EMF core — no editing-domain or transaction dependency — so the notification-observing
 * recorders share one translation instead of copying it:
 *
 * <ul>
 *   <li>{@link NotificationChangeRecorder} feeds one notification at a time off an {@code EContentAdapter};</li>
 *   <li>{@link TransactionalChangeRecorder} feeds a committed transaction's whole notification batch.</li>
 * </ul>
 *
 * Callers filter {@link Notification#isTouch() touch} notifications; this only handles real changes.
 */
final class NotificationTranslator {

    private final EmfElementIds ids;

    NotificationTranslator(EmfElementIds ids) {
        this.ids = ids;
    }

    void translate(Notification n, Consumer<AbstractOperation> sink) {
        Object notifier = n.getNotifier();
        if (notifier instanceof Resource) {
            translateResource(n, sink);
            return;
        }
        if (!(notifier instanceof EObject owner) || !(n.getFeature() instanceof EStructuralFeature feature)) {
            return;
        }
        if (EmfMaps.isMapEntry(owner)) {
            translateMapEntryChange(owner, feature, n, sink); // a value change on an existing map entry
            return;
        }
        if (feature instanceof EReference r && EmfMaps.isMapFeature(r)) {
            translateMapFeature(owner, r, n, sink);            // a put (new key) or remove on a map feature
            return;
        }
        if (EmfFeatureMaps.isFeatureMapMember(feature)) {
            return; // a derived member view — the group feature's own notification is authoritative
        }
        if (feature instanceof EAttribute fmGroup && EmfFeatureMaps.isFeatureMapFeature(fmGroup)) {
            translateFeatureMapFeature(owner, fmGroup, n, sink); // an add/remove on a feature-map group
            return;
        }
        if (feature instanceof EAttribute attribute) {
            translateAttribute(owner, attribute, n, sink);
        } else if (feature instanceof EReference reference) {
            translateReference(owner, reference, n, sink);
        }
    }

    // ---- FeatureMap (spec §4.1) ------------------------------------------------

    /** An add (ADD/ADD_MANY) or remove (REMOVE/REMOVE_MANY) of entries on a feature-map group feature. */
    private void translateFeatureMapFeature(EObject owner, EAttribute fmFeature, Notification n,
                                            Consumer<AbstractOperation> sink) {
        switch (n.getEventType()) {
            case Notification.ADD -> addEntry(owner, fmFeature, (FeatureMap.Entry) n.getNewValue(), n.getPosition(), sink);
            case Notification.ADD_MANY -> {
                int index = n.getPosition();
                for (Object entry : (List<?>) n.getNewValue()) {
                    addEntry(owner, fmFeature, (FeatureMap.Entry) entry, index++, sink);
                }
            }
            case Notification.REMOVE ->
                    removeEntry(owner, fmFeature, (FeatureMap.Entry) n.getOldValue(), n.getPosition(), sink);
            case Notification.REMOVE_MANY -> {
                // A contiguous range removed from getPosition(); each removal shifts the tail down, so the
                // same start index addresses the next entry in turn (mirrors the ordered entry list).
                int index = Math.max(n.getPosition(), 0);
                for (Object entry : (List<?>) n.getOldValue()) {
                    removeEntry(owner, fmFeature, (FeatureMap.Entry) entry, index, sink);
                }
            }
            // A reorder within the group — e.g. dragging a derived member (writers over people) in the editor,
            // which moves the backing entry inside the group. Indices are in the group's own coordinate space.
            case Notification.MOVE ->
                    moveEntry(owner, fmFeature, (FeatureMap.Entry) n.getNewValue(), (Integer) n.getOldValue(),
                            n.getPosition(), sink);
            default -> { /* SET/UNSET of a whole feature map: out of scope */ }
        }
    }

    /** A reorder of one group entry from {@code oldIndex} to {@code newIndex}; the contained element is preserved. */
    private void moveEntry(EObject owner, EAttribute fmFeature, FeatureMap.Entry raw, int oldIndex, int newIndex,
                           Consumer<AbstractOperation> sink) {
        FeatureMapEntry entry = EmfFeatureMaps.entryOf(raw, ids::of);
        sink.accept(new FeatureMapMoveOperation(ids.of(owner), fmFeature.getName(), entry, oldIndex, newIndex));
    }

    private void addEntry(EObject owner, EAttribute fmFeature, FeatureMap.Entry raw, int index,
                          Consumer<AbstractOperation> sink) {
        EStructuralFeature member = raw.getEStructuralFeature();
        FeatureMapEntry entry = EmfFeatureMaps.entryOf(raw, ids::of);
        // A contained member's value element is created before the entry op that references it by id.
        if (entry.isReference() && EmfFeatureMaps.isContainmentMember(member) && raw.getValue() instanceof EObject value) {
            sink.accept(new CreateDeleteOperation(EmfModelMapper.toModelElement(value, ids::of), false));
        }
        sink.accept(new FeatureMapOperation(ids.of(owner), fmFeature.getName(), true, index, entry));
    }

    private void removeEntry(EObject owner, EAttribute fmFeature, FeatureMap.Entry raw, int index,
                             Consumer<AbstractOperation> sink) {
        EStructuralFeature member = raw.getEStructuralFeature();
        FeatureMapEntry entry = EmfFeatureMaps.entryOf(raw, ids::of);
        sink.accept(new FeatureMapOperation(ids.of(owner), fmFeature.getName(), false, index, entry));
        // A contained member's value element is deleted after the entry op that released it.
        if (entry.isReference() && EmfFeatureMaps.isContainmentMember(member) && raw.getValue() instanceof EObject value) {
            sink.accept(new CreateDeleteOperation(EmfModelMapper.toModelElement(value, ids::of), true));
        }
    }

    // ---- EMap (spec §4.1) ------------------------------------------------------

    /** A put of a new key (ADD) or a remove (REMOVE) on a map-valued feature. */
    private void translateMapFeature(EObject owner, EReference mapRef, Notification n,
                                     Consumer<AbstractOperation> sink) {
        switch (n.getEventType()) {
            case Notification.ADD -> putEntry(owner, mapRef, (EObject) n.getNewValue(), sink);
            case Notification.ADD_MANY -> {
                for (Object entry : (List<?>) n.getNewValue()) {
                    putEntry(owner, mapRef, (EObject) entry, sink);
                }
            }
            case Notification.REMOVE -> removeEntry(owner, mapRef, (EObject) n.getOldValue(), sink);
            case Notification.REMOVE_MANY -> {
                for (Object entry : (List<?>) n.getOldValue()) {
                    removeEntry(owner, mapRef, (EObject) entry, sink);
                }
            }
            default -> { /* SET/UNSET of a whole map, MOVE (maps are unordered): out of scope */ }
        }
    }

    private void putEntry(EObject owner, EReference mapRef, EObject entry, Consumer<AbstractOperation> sink) {
        Object key = EmfMaps.keyOf(mapRef, entry, ids::of);
        Object rawKey = entry.eGet(EmfMaps.keyFeature(mapRef));
        Object rawValue = entry.eGet(EmfMaps.valueFeature(mapRef));
        MapValue cell = EmfMaps.cellOf(mapRef, rawValue, ids::of);
        // A contained key or value element is created before the entry op that references it by id.
        if (EmfMaps.hasContainmentKey(mapRef) && rawKey instanceof EObject keyElement) {
            sink.accept(new CreateDeleteOperation(EmfModelMapper.toModelElement(keyElement, ids::of), false));
        }
        if (cell.isReference() && EmfMaps.hasContainmentValue(mapRef) && rawValue instanceof EObject value) {
            sink.accept(new CreateDeleteOperation(EmfModelMapper.toModelElement(value, ids::of), false));
        }
        sink.accept(new MapOperation(ids.of(owner), mapRef.getName(), key, null, cell));
    }

    private void removeEntry(EObject owner, EReference mapRef, EObject entry, Consumer<AbstractOperation> sink) {
        Object key = EmfMaps.keyOf(mapRef, entry, ids::of);
        Object rawKey = entry.eGet(EmfMaps.keyFeature(mapRef));
        Object rawValue = entry.eGet(EmfMaps.valueFeature(mapRef));
        MapValue cell = EmfMaps.cellOf(mapRef, rawValue, ids::of);
        sink.accept(new MapOperation(ids.of(owner), mapRef.getName(), key, cell, null));
        // A contained key or value element is deleted after the entry op that released it.
        if (cell.isReference() && EmfMaps.hasContainmentValue(mapRef) && rawValue instanceof EObject value) {
            sink.accept(new CreateDeleteOperation(EmfModelMapper.toModelElement(value, ids::of), true));
        }
        if (EmfMaps.hasContainmentKey(mapRef) && rawKey instanceof EObject keyElement) {
            sink.accept(new CreateDeleteOperation(EmfModelMapper.toModelElement(keyElement, ids::of), true));
        }
    }

    /** A value change on an existing map entry (notifier is the entry EObject). */
    private void translateMapEntryChange(EObject entry, EStructuralFeature feature, Notification n,
                                         Consumer<AbstractOperation> sink) {
        EObject owner = entry.eContainer();
        EReference mapRef = entry.eContainmentFeature();
        if (owner == null || mapRef == null
                || !EmfMaps.isMapFeature(mapRef) || !feature.equals(EmfMaps.valueFeature(mapRef))) {
            return; // only value changes on a real map entry (key mutation is unsupported)
        }
        if (n.getEventType() != Notification.SET && n.getEventType() != Notification.UNSET) {
            return;
        }
        Object key = EmfMaps.keyOf(mapRef, entry, ids::of);
        sink.accept(new MapOperation(ids.of(owner), mapRef.getName(), key,
                EmfMaps.cellOf(mapRef, n.getOldValue(), ids::of), EmfMaps.cellOf(mapRef, n.getNewValue(), ids::of)));
    }

    private void translateAttribute(EObject owner, EAttribute attribute, Notification n,
                                    Consumer<AbstractOperation> sink) {
        if (attribute.isMany()) {
            translateManyAttribute(owner, attribute, n, sink);
            return;
        }
        switch (n.getEventType()) {
            case Notification.SET, Notification.UNSET -> sink.accept(new AttributeOperation(
                    ids.of(owner), attribute.getName(),
                    EmfEnums.toStorable(attribute, n.getOldValue()), EmfEnums.toStorable(attribute, n.getNewValue())));
            default -> { /* ignore */ }
        }
    }

    /** An add/remove/move on a many-valued attribute — the datatype analogue of a multi-reference edit. */
    private void translateManyAttribute(EObject owner, EAttribute attribute, Notification n,
                                        Consumer<AbstractOperation> sink) {
        String feature = attribute.getName();
        boolean unique = attribute.isUnique(); // a set (EDataTypeUniqueEList) vs a bag; carried so the merge set-unions
        switch (n.getEventType()) {
            case Notification.ADD -> sink.accept(new MultiAttributeOperation(ids.of(owner), feature, true, position(n),
                    java.util.Collections.singletonList(EmfEnums.toStorable(attribute, n.getNewValue())), unique));
            case Notification.ADD_MANY -> sink.accept(new MultiAttributeOperation(ids.of(owner), feature,
                    true, position(n), storableList(attribute, n.getNewValue()), unique));
            case Notification.REMOVE -> sink.accept(new MultiAttributeOperation(ids.of(owner), feature, false, position(n),
                    java.util.Collections.singletonList(EmfEnums.toStorable(attribute, n.getOldValue())), unique));
            case Notification.REMOVE_MANY -> sink.accept(new MultiAttributeOperation(ids.of(owner), feature,
                    false, position(n), storableList(attribute, n.getOldValue()), unique));
            case Notification.MOVE -> sink.accept(new MAttributeMoveOperation(ids.of(owner), feature,
                    EmfEnums.toStorable(attribute, n.getNewValue()), (Integer) n.getOldValue(), position(n)));
            default -> { /* SET/UNSET of a whole list: out of scope */ }
        }
    }

    private static List<Object> storableList(EAttribute attribute, Object rawList) {
        List<Object> out = new java.util.ArrayList<>();
        for (Object value : (List<?>) rawList) {
            out.add(EmfEnums.toStorable(attribute, value));
        }
        return out;
    }

    private void translateReference(EObject owner, EReference reference, Notification n,
                                    Consumer<AbstractOperation> sink) {
        String feature = reference.getName();
        String opposite = EmfModelMapper.oppositeFeatureName(reference);
        switch (n.getEventType()) {
            case Notification.SET, Notification.UNSET -> sink.accept(new SingleReferenceOperation(
                    ids.of(owner), feature, opposite != null, opposite,
                    refId(n.getOldValue()), refId(n.getNewValue())));
            case Notification.ADD -> add(owner, reference, feature, (EObject) n.getNewValue(), position(n), sink);
            case Notification.ADD_MANY -> {
                int pos = position(n);
                for (Object added : (List<?>) n.getNewValue()) {
                    add(owner, reference, feature, (EObject) added, pos++, sink);
                }
            }
            case Notification.REMOVE -> remove(owner, reference, feature, (EObject) n.getOldValue(), position(n), sink);
            case Notification.REMOVE_MANY -> {
                for (Object removed : (List<?>) n.getOldValue()) {
                    remove(owner, reference, feature, (EObject) removed, position(n), sink);
                }
            }
            case Notification.MOVE -> sink.accept(new MReferenceMoveOperation(
                    ids.of(owner), feature, ids.of((EObject) n.getNewValue()),
                    (Integer) n.getOldValue(), position(n)));
            default -> { /* ignore */ }
        }
    }

    private void translateResource(Notification n, Consumer<AbstractOperation> sink) {
        if (n.getFeatureID(Resource.class) != Resource.RESOURCE__CONTENTS) {
            return;
        }
        switch (n.getEventType()) {
            case Notification.ADD -> sink.accept(new CreateDeleteOperation(
                    EmfModelMapper.toModelElement((EObject) n.getNewValue(), ids::of), false));
            case Notification.REMOVE -> sink.accept(new CreateDeleteOperation(
                    EmfModelMapper.toModelElement((EObject) n.getOldValue(), ids::of), true));
            default -> { /* ignore */ }
        }
    }

    /** A containment add both creates the element and links it; a cross-ref add only links. */
    private void add(EObject owner, EReference reference, String feature, EObject added, int index,
                     Consumer<AbstractOperation> sink) {
        if (reference.isContainment()) {
            sink.accept(new CreateDeleteOperation(EmfModelMapper.toModelElement(added, ids::of), false));
        }
        String opposite = EmfModelMapper.oppositeFeatureName(reference);
        sink.accept(new MultiReferenceOperation(
                ids.of(owner), feature, opposite != null, opposite, true, index, List.of(ids.of(added))));
    }

    private void remove(EObject owner, EReference reference, String feature, EObject removed, int index,
                        Consumer<AbstractOperation> sink) {
        String opposite = EmfModelMapper.oppositeFeatureName(reference);
        sink.accept(new MultiReferenceOperation(
                ids.of(owner), feature, opposite != null, opposite, false, index, List.of(ids.of(removed))));
        if (reference.isContainment()) {
            sink.accept(new CreateDeleteOperation(EmfModelMapper.toModelElement(removed, ids::of), true));
        }
    }

    private ModelElementId refId(Object value) {
        return value instanceof EObject eo ? ids.of(eo) : null;
    }

    private static int position(Notification n) {
        return Math.max(n.getPosition(), 0);
    }
}
