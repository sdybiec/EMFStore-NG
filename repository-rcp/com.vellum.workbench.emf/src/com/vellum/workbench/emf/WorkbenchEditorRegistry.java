package com.vellum.workbench.emf;

import com.vellum.workbench.core.editor.EditorRegistry;
import java.util.Optional;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.content.IContentType;
import org.eclipse.core.runtime.content.IContentTypeManager;
import org.eclipse.ui.IEditorDescriptor;
import org.eclipse.ui.PlatformUI;

/**
 * Production {@link EditorRegistry} over Eclipse's editor registry (drill-down
 * {@code vellum-rcp-emf-onboarding.md} §5). Reports the editor registered for a content type via the
 * {@code org.eclipse.ui.editors} content-type binding — i.e. a metamodel's generated EMF editor. The workbench's
 * generic default editors (the platform text editor, the system in-place/external editor) are treated as
 * <em>not registered</em>, so a model with no purpose-built editor falls back to the reflective editor.
 */
public final class WorkbenchEditorRegistry implements EditorRegistry {

    @Override
    public Optional<String> editorForContentType(String contentTypeId) {
        IContentTypeManager contentTypes = Platform.getContentTypeManager();
        IContentType contentType = contentTypes == null ? null : contentTypes.getContentType(contentTypeId);
        if (contentType == null) {
            return Optional.empty();
        }
        // A dummy file name lets the registry resolve purely by content-type binding.
        IEditorDescriptor editor = PlatformUI.getWorkbench().getEditorRegistry()
                .getDefaultEditor("model", contentType);
        if (editor == null || isGenericFallback(editor)) {
            return Optional.empty();
        }
        return Optional.of(editor.getId());
    }

    /** The platform's built-in fallbacks are not a purpose-built editor for the content type. */
    private static boolean isGenericFallback(IEditorDescriptor editor) {
        String id = editor.getId();
        return "org.eclipse.ui.DefaultTextEditor".equals(id)
                || "org.eclipse.ui.systemInPlaceEditor".equals(id)
                || "org.eclipse.ui.systemExternalEditor".equals(id);
    }
}
