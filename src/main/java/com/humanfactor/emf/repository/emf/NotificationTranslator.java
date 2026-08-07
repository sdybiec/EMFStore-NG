package com.humanfactor.emf.repository.emf;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.Resource;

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
        if (feature instanceof EAttribute attribute) {
            translateAttribute(owner, attribute, n, sink);
        } else if (feature instanceof EReference reference) {
            translateReference(owner, reference, n, sink);
        }
    }

    private void translateAttribute(EObject owner, EAttribute attribute, Notification n,
                                    Consumer<AbstractOperation> sink) {
        if (attribute.isMany()) {
            return; // multi-valued attributes are out of scope for this increment
        }
        switch (n.getEventType()) {
            case Notification.SET, Notification.UNSET -> sink.accept(new AttributeOperation(
                    ids.of(owner), attribute.getName(),
                    EmfEnums.toStorable(attribute, n.getOldValue()), EmfEnums.toStorable(attribute, n.getNewValue())));
            default -> { /* ignore */ }
        }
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
