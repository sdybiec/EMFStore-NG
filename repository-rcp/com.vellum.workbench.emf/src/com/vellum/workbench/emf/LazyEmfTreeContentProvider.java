package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.emf.LazyTreeModel;
import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.util.EContentAdapter;
import org.eclipse.jface.viewers.ILazyTreeContentProvider;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.jface.viewers.Viewer;

/**
 * Lazy content provider for the reflective editor's virtualized ({@code SWT.VIRTUAL}) tree. Child counts and
 * indexed children come from a {@link LazyTreeModel} — the model's containment structure — so the viewer
 * materializes only the rows currently on screen. Expanding a container with tens of thousands of children no
 * longer builds a widget (or an item-provider wrapper) for every one; it builds them for the visible window and
 * fetches the rest lazily as the user scrolls.
 *
 * <p>Model edits are folded in by watching the resource: a containment add/remove invalidates the affected
 * container's cached child list and refreshes that node, which under {@code SWT.VIRTUAL} re-queries only the
 * visible rows — so an edit on a huge branch stays cheap too.
 */
final class LazyEmfTreeContentProvider implements ILazyTreeContentProvider {

    private TreeViewer viewer;
    private LazyTreeModel model;
    private Resource resource;
    private EContentAdapter watcher;

    @Override
    public void inputChanged(Viewer newViewer, Object oldInput, Object newInput) {
        detach();
        this.viewer = newViewer instanceof TreeViewer tree ? tree : null;
        this.model = newInput == null ? null : new LazyTreeModel(newInput);
        if (newInput instanceof Resource newResource) {
            this.resource = newResource;
            watcher = new EContentAdapter() {
                @Override
                public void notifyChanged(Notification notification) {
                    super.notifyChanged(notification);
                    onModelChanged(notification);
                }
            };
            resource.eAdapters().add(watcher);
        }
    }

    @Override
    public void updateChildCount(Object element, int currentChildCount) {
        if (model == null || viewer == null) {
            return;
        }
        int count = model.childCount(element);
        if (count != currentChildCount) {
            viewer.setChildCount(element, count);
        }
    }

    @Override
    public void updateElement(Object parent, int index) {
        if (model == null || viewer == null) {
            return;
        }
        Object child = model.child(parent, index);
        if (child == null) {
            return; // a stale probe past the current child count — ignore
        }
        viewer.replace(parent, index, child);
        // setHasChildren, not setChildCount: the tree only needs to know whether this row has a twisty. Computing the
        // exact count here would snapshot the child's whole content list for every row scrolled past — thousands of
        // throwaway allocations that made fast scrolling janky. The real count is fetched (once) if the user expands.
        viewer.setHasChildren(child, model.hasChildren(child));
    }

    @Override
    public Object getParent(Object element) {
        return model == null ? null : model.parent(element);
    }

    @Override
    public void dispose() {
        detach();
        viewer = null;
        model = null;
    }

    private void detach() {
        if (watcher != null && resource != null) {
            resource.eAdapters().remove(watcher);
        }
        watcher = null;
        resource = null;
    }

    /** A containment add/remove: drop the container's cached children and refresh it (cheap under SWT.VIRTUAL). */
    private void onModelChanged(Notification notification) {
        if (notification.isTouch()
                || !(notification.getFeature() instanceof EReference reference) || !reference.isContainment()) {
            return;
        }
        Object container = notification.getNotifier();
        if (viewer == null || viewer.getControl().isDisposed()) {
            return;
        }
        viewer.getControl().getDisplay().asyncExec(() -> {
            if (model == null || viewer.getControl().isDisposed()) {
                return;
            }
            model.invalidate(container);
            Object node = container instanceof EObject ? container : viewer.getInput();
            // Resize the node's virtual child array first: under SWT.VIRTUAL, refresh() alone does not add or drop a
            // child slot, so an appended row would never appear (and a removed one never disappears). setChildCount
            // adjusts the slot count — the new trailing row then materializes via updateElement when it scrolls into
            // view — and the follow-up refresh re-fetches the rows that shifted on a middle insert/remove. Both touch
            // only the visible window, so this stays cheap on a huge branch.
            viewer.setChildCount(node, model.childCount(node));
            viewer.refresh(node);
        });
    }
}
