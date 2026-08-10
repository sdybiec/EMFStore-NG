package com.vellum.workbench.core.editor;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ModelEditorSelector} (drill-down {@code vellum-rcp-emf-onboarding.md} §5): a registered content-type
 * editor wins; the reflective editor is the fallback.
 */
class ModelEditorSelectorTest {

    /** A fake registry: content-type id → registered editor id. */
    private static EditorRegistry registry(Map<String, String> byContentType) {
        return contentTypeId -> Optional.ofNullable(byContentType.get(contentTypeId));
    }

    @Test
    void usesTheRegisteredEditorForTheContentType() {
        ModelEditorSelector selector = new ModelEditorSelector(
                registry(Map.of("com.example.library", "com.example.library.editor")));

        EditorSelection selection = selector.select("com.example.library");

        assertFalse(selection.isReflective());
        assertEquals("com.example.library.editor", selection.editorId());
    }

    @Test
    void fallsBackToReflectiveWhenNoneRegistered() {
        ModelEditorSelector selector = new ModelEditorSelector(registry(Map.of()));
        assertTrue(selector.select("com.example.unknown").isReflective());
    }

    @Test
    void nullOrBlankContentTypeIsReflective() {
        ModelEditorSelector selector = new ModelEditorSelector(registry(Map.of("x", "e")));
        assertTrue(selector.select((String) null).isReflective());
        assertTrue(selector.select("  ").isReflective());
    }

    @Test
    void mostSpecificContentTypeWithAnEditorWins() {
        // Only the base type has a registered editor; the precise type does not.
        ModelEditorSelector selector = new ModelEditorSelector(
                registry(Map.of("org.eclipse.emf.ecore.xmi", "com.example.xmiEditor")));

        // ids passed most-specific first: precise (no editor) → base (has one).
        EditorSelection selection = selector.select(List.of("com.example.library", "org.eclipse.emf.ecore.xmi"));

        assertEquals("com.example.xmiEditor", selection.editorId());
    }

    @Test
    void theMoreSpecificEditorBeatsTheBaseTypeEditor() {
        ModelEditorSelector selector = new ModelEditorSelector(registry(Map.of(
                "com.example.library", "com.example.library.editor",
                "org.eclipse.emf.ecore.xmi", "com.example.xmiEditor")));

        EditorSelection selection = selector.select(List.of("com.example.library", "org.eclipse.emf.ecore.xmi"));

        assertEquals("com.example.library.editor", selection.editorId(), "specific editor wins over the base type");
    }
}
