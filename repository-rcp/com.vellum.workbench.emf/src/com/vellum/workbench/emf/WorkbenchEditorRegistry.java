package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.editor.EditorRegistry;
import java.util.Optional;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.content.IContentType;
import org.eclipse.core.runtime.content.IContentTypeManager;
import org.eclipse.ui.IEditorDescriptor;
import org.eclipse.ui.PlatformUI;

/**
 * Production {@link EditorRegistry} over Eclipse's editor registry (drill-down
 * {@code vellum-rcp-emf-onboarding.md} §4.1). Reports the default editor Eclipse resolves for a content type via
 * the {@code org.eclipse.ui.editors} content-type binding — i.e. a metamodel's generated EMF editor.
 *
 * <p>It returns whatever Eclipse resolves (a dummy file name forces resolution purely by content type); deciding
 * whether that id is a purpose-built editor or a generic/reflective fallback is the job of
 * {@code ModelEditorSelector} (its tunable fallback set), so that policy stays SWT-free and headless-tested.
 */
public final class WorkbenchEditorRegistry implements EditorRegistry {

    @Override
    public Optional<String> editorForContentType(String contentTypeId) {
        IContentTypeManager contentTypes = Platform.getContentTypeManager();
        IContentType contentType = contentTypes == null ? null : contentTypes.getContentType(contentTypeId);
        if (contentType == null) {
            return Optional.empty();
        }
        IEditorDescriptor editor = PlatformUI.getWorkbench().getEditorRegistry()
                .getDefaultEditor("model", contentType);
        return editor == null ? Optional.empty() : Optional.of(editor.getId());
    }
}
