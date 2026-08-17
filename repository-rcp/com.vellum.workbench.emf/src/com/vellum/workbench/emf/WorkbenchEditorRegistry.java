package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.editor.EditorRegistry;
import java.util.Optional;
import org.eclipse.core.runtime.IConfigurationElement;
import org.eclipse.core.runtime.IExtensionRegistry;
import org.eclipse.core.runtime.Platform;

/**
 * Production {@link EditorRegistry} over Eclipse's editor extensions (drill-down
 * {@code vellum-rcp-emf-onboarding.md} §4.1). Reports the editor a metamodel's generated EMF editor declares for a
 * content type via its {@code org.eclipse.ui.editors} → {@code contentTypeBinding}.
 *
 * <p>It reads the binding straight from the <em>extension registry</em> rather than asking
 * {@code IEditorRegistry.getDefaultEditor(name, contentType)}: that API resolves primarily by file name and, for a
 * model with no file (Vellum opens from a checkout, so the synthetic name has no metamodel extension), collapses to
 * the universal {@code org.eclipse.ui.DefaultTextEditor} — which would then open a text editor on our model and fail.
 * A content-type-only binding, by contrast, is unambiguous in the extension registry. Deciding whether the resulting
 * id is a purpose-built editor or a generic/reflective fallback stays with {@code ModelEditorSelector} (its tunable
 * fallback set), so a metamodel with no generated editor (whose only binding is the platform text editor's) yields a
 * fallback id and the reflective editor is used — never a text editor.
 */
public final class WorkbenchEditorRegistry implements EditorRegistry {

    @Override
    public Optional<String> editorForContentType(String contentTypeId) {
        if (contentTypeId == null || contentTypeId.isBlank()) {
            return Optional.empty();
        }
        IExtensionRegistry extensions = Platform.getExtensionRegistry();
        if (extensions == null) {
            return Optional.empty();
        }
        for (IConfigurationElement editor : extensions.getConfigurationElementsFor("org.eclipse.ui.editors")) {
            if (!"editor".equals(editor.getName())) {
                continue;
            }
            for (IConfigurationElement binding : editor.getChildren("contentTypeBinding")) {
                if (contentTypeId.equals(binding.getAttribute("contentTypeId"))) {
                    String editorId = editor.getAttribute("id");
                    if (editorId != null && !editorId.isBlank()) {
                        return Optional.of(editorId);
                    }
                }
            }
        }
        return Optional.empty();
    }
}
