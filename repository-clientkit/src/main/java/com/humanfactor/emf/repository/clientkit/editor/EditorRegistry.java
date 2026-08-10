package com.humanfactor.emf.repository.clientkit.editor;

import java.util.Optional;

/**
 * Looks up the editor registered for a content type (drill-down {@code vellum-rcp-emf-onboarding.md} §5). The seam
 * that keeps {@link ModelEditorSelector} headless-testable; the production binding wraps Eclipse's
 * {@code IEditorRegistry} content-type editor associations (the {@code org.eclipse.ui.editors} contentTypeBinding
 * extension). Returns empty when no editor is registered for the content type.
 */
@FunctionalInterface
public interface EditorRegistry {

    Optional<String> editorForContentType(String contentTypeId);
}
