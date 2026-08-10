package com.vellum.workbench.core.editor;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Chooses the editor to open a model in (drill-down {@code vellum-rcp-emf-onboarding.md} §5): if an EMF editor is
 * registered for the model's content type, use it; otherwise fall back to the reflective editor.
 *
 * <p>Eclipse content types form a hierarchy (a model's precise type refines a base type), so {@link #select(List)}
 * takes the content-type ids most-specific first and picks the first with a registered editor — the specific
 * editor wins over one bound to a base type, and the reflective editor is used only when none matches. SWT-free
 * and headless-testable over the {@link EditorRegistry} seam.
 */
public final class ModelEditorSelector {

    private final EditorRegistry registry;

    public ModelEditorSelector(EditorRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    /** Select an editor for a single content type (or reflective if it is {@code null}/blank/unregistered). */
    public EditorSelection select(String contentTypeId) {
        return select(contentTypeId == null ? List.of() : List.of(contentTypeId));
    }

    /**
     * Select an editor given the model's content-type ids, most-specific first. Returns the registered editor for
     * the most specific content type that has one; otherwise the reflective editor.
     */
    public EditorSelection select(List<String> contentTypeIdsMostSpecificFirst) {
        if (contentTypeIdsMostSpecificFirst != null) {
            for (String contentTypeId : contentTypeIdsMostSpecificFirst) {
                if (contentTypeId == null || contentTypeId.isBlank()) {
                    continue;
                }
                Optional<String> editorId = registry.editorForContentType(contentTypeId);
                if (editorId.isPresent()) {
                    return EditorSelection.registered(editorId.get());
                }
            }
        }
        return EditorSelection.reflectiveFallback();
    }
}
