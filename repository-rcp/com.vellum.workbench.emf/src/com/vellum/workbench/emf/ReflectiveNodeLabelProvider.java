package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.emf.MoreNode;
import com.humanfactor.emf.repository.clientkit.emf.ReflectiveLabels;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.swt.graphics.Image;
import org.eclipse.ui.ISharedImages;
import org.eclipse.ui.PlatformUI;

/**
 * A lightweight label provider for the reflective editor's virtualized tree. It labels each element directly from
 * the model ({@link ReflectiveLabels#textOf}) and uses one shared workbench image for every node.
 *
 * <p>The EMF.Edit {@code AdapterFactoryLabelProvider} is the usual choice, but it routes every row through
 * {@code ComposedAdapterFactory.adapt} and {@code ReflectiveItemProvider}, attaches an item-provider adapter to each
 * element, and — the costly part — asks the item provider for an image, which builds a {@code ComposedImage} that is
 * liable to allocate a fresh SWT image per call. For a virtualized tree that computes a label for every row scrolled
 * into view, that per-row cost made paging through a large branch take seconds. Reading one attribute and reusing a
 * shared image removes it; the Properties view still uses the full item-provider provider for rich rendering.
 */
final class ReflectiveNodeLabelProvider extends LabelProvider {

    private final Image image =
            PlatformUI.getWorkbench().getSharedImages().getImage(ISharedImages.IMG_OBJ_ELEMENT);

    @Override
    public String getText(Object element) {
        long t0 = TreeProfiler.enabled() ? System.nanoTime() : 0L;
        String text = label(element);
        if (TreeProfiler.enabled()) {
            TreeProfiler.record("getText", System.nanoTime() - t0);
        }
        return text;
    }

    private static String label(Object element) {
        if (element instanceof MoreNode more) {
            // An expandable chunk node — expand it to reveal the next page of a large child list.
            return String.format("%,d more…", more.remaining());
        }
        return element instanceof EObject eo ? ReflectiveLabels.textOf(eo) : String.valueOf(element);
    }

    @Override
    public Image getImage(Object element) {
        long t0 = TreeProfiler.enabled() ? System.nanoTime() : 0L;
        Image result = element instanceof EObject ? image : null; // one shared, workbench-managed image — no alloc
        if (TreeProfiler.enabled()) {
            TreeProfiler.record("getImage", System.nanoTime() - t0);
        }
        return result;
    }

    @Override
    public void dispose() {
        // The image belongs to the workbench's shared registry — do not dispose it here.
        super.dispose();
    }
}
