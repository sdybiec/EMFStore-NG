package com.vellum.workbench.emf;

import java.util.Collection;
import org.eclipse.emf.common.notify.AdapterFactory;
import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.edit.provider.IViewerNotification;
import org.eclipse.emf.edit.ui.provider.AdapterFactoryContentProvider;
import org.eclipse.jface.viewers.AbstractTreeViewer;

/**
 * An {@link AdapterFactoryContentProvider} that applies a structural containment add/remove to the tree
 * incrementally — {@code viewer.add} / {@code viewer.remove} of the one affected element — instead of the base
 * class's full {@code refresh(parent)}.
 *
 * <p>The base provider reacts to every model change by refreshing the changed element's whole subtree. For a large
 * model that means rebuilding and re-rendering a parent's entire child list on each edit: adding one Writer to a
 * Library that already holds thousands rebuilt thousands of rows and pegged the CPU for many seconds. An
 * incremental add touches a single row, so the cost is independent of how many siblings the element has.
 *
 * <p>Correct because a reflective containment parent's tree children are the child {@code EObject}s themselves —
 * verified by {@code ReflectiveEditorLargeModelTest} — so the value the notification carries is exactly the element
 * to add or remove. Anything else (non-containment references, attribute sets, moves, label-only updates) falls
 * through to the base class's normal handling.
 */
final class IncrementalTreeContentProvider extends AdapterFactoryContentProvider {

    IncrementalTreeContentProvider(AdapterFactory adapterFactory) {
        super(adapterFactory);
    }

    @Override
    public void notifyChanged(Notification notification) {
        if (notification instanceof IViewerNotification viewerNotification
                && viewerNotification.getElement() != null
                && viewer instanceof AbstractTreeViewer tree
                && !tree.getControl().isDisposed()
                && notification.getFeature() instanceof EReference reference
                && reference.isContainment()) {
            Object parent = viewerNotification.getElement();
            switch (notification.getEventType()) {
                case Notification.ADD -> {
                    tree.add(parent, notification.getNewValue());
                    tree.update(parent, null); // the parent label may show a child count
                    return;
                }
                case Notification.ADD_MANY -> {
                    tree.add(parent, ((Collection<?>) notification.getNewValue()).toArray());
                    tree.update(parent, null);
                    return;
                }
                case Notification.REMOVE -> {
                    tree.remove(notification.getOldValue());
                    tree.update(parent, null);
                    return;
                }
                case Notification.REMOVE_MANY -> {
                    tree.remove(((Collection<?>) notification.getOldValue()).toArray());
                    tree.update(parent, null);
                    return;
                }
                default -> { /* MOVE / SET / etc. — fall through to the base refresh */ }
            }
        }
        super.notifyChanged(notification);
    }
}
