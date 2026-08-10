package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.editor.EditorSelection;
import com.humanfactor.emf.repository.clientkit.editor.ModelEditorSelector;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.content.IContentType;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PartInitException;

/**
 * Opens a model in the right editor (drill-down {@code vellum-rcp-emf-onboarding.md} §5): if an EMF editor is
 * registered for the model's content type, open it; otherwise open the reflective editor. This is where the
 * Model Explorer's "open" action (double-click a MODEL node) lands.
 *
 * <p>The content type is resolved from the model resource's file name via the platform content-type manager, then
 * the SWT-free {@link ModelEditorSelector} makes the decision against the {@link WorkbenchEditorRegistry}.
 */
public final class ModelEditorOpener {

    /** The reflective editor contributed by this bundle (declared in {@code plugin.xml}). */
    public static final String REFLECTIVE_EDITOR_ID = ModelEditorSelector.VELLUM_REFLECTIVE_EDITOR_ID;

    private final ModelEditorSelector selector = new ModelEditorSelector(new WorkbenchEditorRegistry());

    /**
     * Open {@code input} for the model whose resource is named {@code resourceName} (e.g. {@code "Library.xmi"}),
     * choosing a registered content-type editor when one exists, else the reflective editor.
     */
    public IEditorPart open(IWorkbenchPage page, IEditorInput input, String resourceName) throws PartInitException {
        EditorSelection selection = selector.select(contentTypeIds(resourceName));
        String editorId = selection.isReflective() ? REFLECTIVE_EDITOR_ID : selection.editorId();
        return page.openEditor(input, editorId);
    }

    /** The content-type ids that match {@code resourceName}, most-specific first (empty ⇒ reflective). */
    private static List<String> contentTypeIds(String resourceName) {
        List<String> ids = new ArrayList<>();
        if (resourceName != null && Platform.getContentTypeManager() != null) {
            for (IContentType contentType : Platform.getContentTypeManager().findContentTypesFor(resourceName)) {
                ids.add(contentType.getId());
            }
        }
        return ids;
    }
}
