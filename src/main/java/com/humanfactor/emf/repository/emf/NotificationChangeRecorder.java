package com.humanfactor.emf.repository.emf;

import com.humanfactor.emf.repository.client.ChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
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
import org.eclipse.emf.ecore.util.EContentAdapter;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.util.List;
import java.util.function.Consumer;

/**
 * EMF-notification-driven {@link ChangeRecorder} (spec §5.2, §5.4). Instead of an
 * explicit editing API, it observes a live EMF model through an {@link EContentAdapter}
 * and translates each EMF {@link Notification} into the corresponding operation —
 * producing the <b>same</b> operations that {@code ApiChangeRecorder} produces by hand.
 *
 * <p>Command boundaries for composites can be opened/closed manually via
 * {@link #beginComposite()} / {@link #endComposite()}; {@link CommandStackChangeRecorder}
 * wires them automatically from an EMF command stack so each command becomes one composite.
 */
public final class NotificationChangeRecorder implements ChangeRecorder {

    private final XMIResource resource;
    private final EmfElementIds ids;
    private ProjectSpace projectSpace;
    private EContentAdapter adapter;
    private Consumer<AbstractOperation> sink; // null ⇒ append straight to the pending list
    private boolean suspended; // while true, translated operations are dropped, not recorded

    public NotificationChangeRecorder(XMIResource resource) {
        this.resource = resource;
        this.ids = new EmfElementIds(resource);
    }

    @Override
    public void install(ProjectSpace projectSpace) {
        this.projectSpace = projectSpace;
        this.adapter = new EContentAdapter() {
            @Override
            public void notifyChanged(Notification notification) {
                super.notifyChanged(notification); // keep the content adapter attached to new content
                if (!notification.isTouch()) {
                    translate(notification);
                }
            }
        };
        resource.eAdapters().add(adapter);
    }

    @Override
    public void uninstall() {
        if (adapter != null) {
            resource.eAdapters().remove(adapter);
            adapter = null;
        }
    }

    /**
     * Redirects translated operations to a custom {@code sink} instead of the pending list.
     * Used by {@link CommandStackChangeRecorder} to buffer one command's operations before
     * grouping them; pass {@code null} to restore the default (append to the pending list).
     */
    void setSink(Consumer<AbstractOperation> sink) {
        this.sink = sink;
    }

    /**
     * Stops recording the operations this recorder translates until {@link #resume()}. This is how a
     * synchronizing client applies <em>incoming remote</em> changes to its live EMF model without
     * echoing them straight back as new local edits: the {@code SynchronizationController.update()}
     * mutates the model (firing EMF notifications), but while suspended those notifications are
     * dropped instead of appended to the pending change set. Idempotent; safe to nest around a single
     * update because {@link #resume()} simply clears the flag.
     */
    public void suspend() {
        this.suspended = true;
    }

    /** Resumes recording after {@link #suspend()}. */
    public void resume() {
        this.suspended = false;
    }

    @Override
    public void beginComposite() {
        projectSpace.beginComposite();
    }

    @Override
    public void endComposite() {
        projectSpace.endComposite();
    }

    // ---- notification → operation ---------------------------------------------

    private void translate(Notification n) {
        Object notifier = n.getNotifier();
        if (notifier instanceof Resource) {
            translateResource(n);
            return;
        }
        if (!(notifier instanceof EObject owner) || !(n.getFeature() instanceof EStructuralFeature feature)) {
            return;
        }
        if (feature instanceof EAttribute attribute) {
            translateAttribute(owner, attribute, n);
        } else if (feature instanceof EReference reference) {
            translateReference(owner, reference, n);
        }
    }

    private void translateAttribute(EObject owner, EAttribute attribute, Notification n) {
        if (attribute.isMany()) {
            return; // multi-valued attributes are out of scope for this increment
        }
        switch (n.getEventType()) {
            case Notification.SET, Notification.UNSET -> record(new AttributeOperation(
                    ids.of(owner), attribute.getName(),
                    EmfEnums.toStorable(attribute, n.getOldValue()), EmfEnums.toStorable(attribute, n.getNewValue())));
            default -> { /* ignore */ }
        }
    }

    private void translateReference(EObject owner, EReference reference, Notification n) {
        String feature = reference.getName();
        switch (n.getEventType()) {
            case Notification.SET, Notification.UNSET -> record(new SingleReferenceOperation(
                    ids.of(owner), feature, refId(n.getOldValue()), refId(n.getNewValue())));
            case Notification.ADD -> add(owner, reference, feature, (EObject) n.getNewValue(), position(n));
            case Notification.ADD_MANY -> {
                int pos = position(n);
                for (Object added : (List<?>) n.getNewValue()) {
                    add(owner, reference, feature, (EObject) added, pos++);
                }
            }
            case Notification.REMOVE -> remove(owner, reference, feature, (EObject) n.getOldValue(), position(n));
            case Notification.REMOVE_MANY -> {
                for (Object removed : (List<?>) n.getOldValue()) {
                    remove(owner, reference, feature, (EObject) removed, position(n));
                }
            }
            case Notification.MOVE -> record(new MReferenceMoveOperation(
                    ids.of(owner), feature, ids.of((EObject) n.getNewValue()),
                    (Integer) n.getOldValue(), position(n)));
            default -> { /* ignore */ }
        }
    }

    private void translateResource(Notification n) {
        if (n.getFeatureID(Resource.class) != Resource.RESOURCE__CONTENTS) {
            return;
        }
        switch (n.getEventType()) {
            case Notification.ADD -> record(new CreateDeleteOperation(
                    EmfModelMapper.toModelElement((EObject) n.getNewValue(), ids::of), false));
            case Notification.REMOVE -> record(new CreateDeleteOperation(
                    EmfModelMapper.toModelElement((EObject) n.getOldValue(), ids::of), true));
            default -> { /* ignore */ }
        }
    }

    /** A containment add both creates the element and links it; a cross-ref add only links. */
    private void add(EObject owner, EReference reference, String feature, EObject added, int index) {
        if (reference.isContainment()) {
            record(new CreateDeleteOperation(EmfModelMapper.toModelElement(added, ids::of), false));
        }
        record(new MultiReferenceOperation(ids.of(owner), feature, true, index, List.of(ids.of(added))));
    }

    private void remove(EObject owner, EReference reference, String feature, EObject removed, int index) {
        record(new MultiReferenceOperation(ids.of(owner), feature, false, index, List.of(ids.of(removed))));
        if (reference.isContainment()) {
            record(new CreateDeleteOperation(EmfModelMapper.toModelElement(removed, ids::of), true));
        }
    }

    private ModelElementId refId(Object value) {
        return value instanceof EObject eo ? ids.of(eo) : null;
    }

    private static int position(Notification n) {
        return Math.max(n.getPosition(), 0);
    }

    private void record(AbstractOperation operation) {
        if (suspended) {
            return; // applying an incoming remote update — don't re-record it as a local edit
        }
        if (sink != null) {
            sink.accept(operation);
        } else {
            projectSpace.record(operation);
        }
    }
}
