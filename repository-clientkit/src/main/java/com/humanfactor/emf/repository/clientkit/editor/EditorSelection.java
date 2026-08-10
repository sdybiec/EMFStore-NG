package com.humanfactor.emf.repository.clientkit.editor;

import java.util.Optional;

/**
 * The editor to open for a model (drill-down {@code vellum-rcp-emf-onboarding.md} §5): either a specific editor
 * registered for the model's content type, or the reflective editor fallback.
 *
 * @param editorId   the registered editor id, or {@code null} for the reflective fallback
 * @param reflective true when no content-type editor was registered and the reflective editor should open
 */
public record EditorSelection(String editorId, boolean reflective) {

    /** Open the specific editor registered for the model's content type. */
    public static EditorSelection registered(String editorId) {
        return new EditorSelection(editorId, false);
    }

    /** No content-type editor is registered — open the reflective editor. */
    public static EditorSelection reflectiveFallback() {
        return new EditorSelection(null, true);
    }

    public boolean isReflective() {
        return reflective;
    }

    /** The registered editor id, present unless this is the reflective fallback. */
    public Optional<String> registeredEditorId() {
        return Optional.ofNullable(editorId);
    }
}
