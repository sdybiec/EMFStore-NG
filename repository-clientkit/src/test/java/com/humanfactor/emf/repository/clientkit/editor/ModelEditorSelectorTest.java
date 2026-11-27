package com.humanfactor.emf.repository.clientkit.editor;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ModelEditorSelector} (drill-down {@code vellum-rcp-emf-onboarding.md} §4.1): a purpose-built
 * content-type editor wins; the platform generics and the reflective editors are treated as the fallback.
 */
class ModelEditorSelectorTest {

    /** A fake registry: content-type id → resolved editor id. */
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
        ModelEditorSelector selector = new ModelEditorSelector(
                registry(Map.of("org.eclipse.emf.ecore.xmi", "com.example.xmiEditor")));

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

    @Test
    void platformDefaultTextEditorIsTreatedAsReflective() {
        ModelEditorSelector selector = new ModelEditorSelector(
                registry(Map.of("com.example.library", "org.eclipse.ui.DefaultTextEditor")));
        assertTrue(selector.select("com.example.library").isReflective(),
                "the platform text editor is not a purpose-built content-type editor");
    }

    @Test
    void reflectiveEditorIdsAreNotMistakenForRegistered() {
        ModelEditorSelector vellum = new ModelEditorSelector(
                registry(Map.of("com.example.library", ModelEditorSelector.VELLUM_REFLECTIVE_EDITOR_ID)));
        ModelEditorSelector emf = new ModelEditorSelector(
                registry(Map.of("com.example.library", ModelEditorSelector.EMF_REFLECTIVE_EDITOR_ID)));

        assertTrue(vellum.select("com.example.library").isReflective());
        assertTrue(emf.select("com.example.library").isReflective());
    }

    @Test
    void aPurposeBuiltEditorOnTheBaseTypeWinsOverAFallbackOnTheSpecificType() {
        // The specific type resolves to the reflective editor (a fallback); the base type has a real editor.
        ModelEditorSelector selector = new ModelEditorSelector(registry(Map.of(
                "com.example.library", ModelEditorSelector.VELLUM_REFLECTIVE_EDITOR_ID,
                "org.eclipse.emf.ecore.xmi", "com.example.xmiEditor")));

        EditorSelection selection = selector.select(List.of("com.example.library", "org.eclipse.emf.ecore.xmi"));

        assertEquals("com.example.xmiEditor", selection.editorId(),
                "a real editor on the base type beats a reflective fallback on the specific type");
    }

    /**
     * The schema-derived route (ADR 0014 phase 6). A family's own editor content-type id, prepended by
     * {@code ModelEditorOpener} ahead of the content types declared for the model's namespace, wins — because a
     * family naming its editor is a stronger statement than a describer naming a namespace.
     *
     * <p>No new mechanism: this is the existing most-specific-first list with one more source feeding it, which is why
     * EMF — whose handler contributes nothing — is unaffected, and why an id no editor is registered for costs one
     * lookup and nothing else.
     */
    @Test
    void aFamilyDerivedIdOutranksTheProbedOnes() {
        ModelEditorSelector selector = new ModelEditorSelector(registry(Map.of(
                "com.vellum.workbench.contenttype.rubric.example.org.orders", "com.example.orders.editor",
                "org.eclipse.core.runtime.xml", "com.example.xmlEditor")));

        // schema-derived first, then what the probe found
        EditorSelection selection = selector.select(List.of(
                "com.vellum.workbench.contenttype.rubric.example.org.orders", "org.eclipse.core.runtime.xml"));

        assertEquals("com.example.orders.editor", selection.editorId());
    }

    /** And an offer nothing is registered for simply falls through to whatever the probe found. */
    @Test
    void anUnregisteredFamilyOfferCostsNothing() {
        ModelEditorSelector selector = new ModelEditorSelector(
                registry(Map.of("org.eclipse.core.runtime.xml", "com.example.xmlEditor")));

        EditorSelection selection = selector.select(List.of(
                "com.vellum.workbench.contenttype.jsonld", "org.eclipse.core.runtime.xml"));

        assertEquals("com.example.xmlEditor", selection.editorId());
    }

    @Test
    void theFallbackSetIsTunable() {
        // Add a legacy Vellum editor id to the fallback set, so it is treated as reflective too.
        Set<String> tuned = Set.of("com.vellum.workbench.legacy.editor");
        ModelEditorSelector selector = new ModelEditorSelector(
                registry(Map.of("com.example.library", "com.vellum.workbench.legacy.editor")), tuned);

        assertTrue(selector.select("com.example.library").isReflective());
    }
}
