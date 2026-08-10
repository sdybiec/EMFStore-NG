package com.humanfactor.emf.repository.clientkit.editor;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Chooses the editor to open a model in (drill-down {@code vellum-rcp-emf-onboarding.md} §4.1): if an EMF editor
 * is registered for the model's content type, use it; otherwise fall back to the reflective editor.
 *
 * <p>"Registered" means a <em>purpose-built</em> editor. The platform's generic editors (the default text editor,
 * the system in-place/external editors) and the reflective editors (Vellum's own and EMF's stock one) are not
 * purpose-built for a metamodel, so an editor id in the {@linkplain #DEFAULT_FALLBACK_EDITOR_IDS fallback set} is
 * treated as "no registered editor" and the search continues — ultimately yielding the reflective fallback. That
 * keeps the reflective editor from being mistaken for a content-type editor and gives a single source of truth for
 * "reflective". The fallback set is the tuning point for the workbench's registered editors; pass a custom set to
 * adjust it.
 *
 * <p>Eclipse content types form a hierarchy, so {@link #select(List)} takes the content-type ids most-specific
 * first and picks the first purpose-built editor. SWT-free and headless-testable over the {@link EditorRegistry}
 * seam.
 */
public final class ModelEditorSelector {

    /** The Vellum reflective editor contributed by {@code com.vellum.workbench.emf} (see {@code ModelEditorOpener}). */
    public static final String VELLUM_REFLECTIVE_EDITOR_ID = "com.vellum.workbench.emf.reflectiveEditor";

    /** EMF's stock "Sample Reflective Ecore Model Editor". */
    public static final String EMF_REFLECTIVE_EDITOR_ID = "org.eclipse.emf.ecore.presentation.ReflectiveEditorID";

    /**
     * Editor ids that are <em>not</em> purpose-built for a content type — the platform generics and the reflective
     * editors — so they never mask the reflective fallback. Tune this for the workbench's registered editors.
     */
    public static final Set<String> DEFAULT_FALLBACK_EDITOR_IDS = Set.of(
            "org.eclipse.ui.DefaultTextEditor",
            "org.eclipse.ui.systemInPlaceEditor",
            "org.eclipse.ui.systemExternalEditor",
            EMF_REFLECTIVE_EDITOR_ID,
            VELLUM_REFLECTIVE_EDITOR_ID);

    private final EditorRegistry registry;
    private final Set<String> fallbackEditorIds;

    public ModelEditorSelector(EditorRegistry registry) {
        this(registry, DEFAULT_FALLBACK_EDITOR_IDS);
    }

    public ModelEditorSelector(EditorRegistry registry, Set<String> fallbackEditorIds) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.fallbackEditorIds = Set.copyOf(Objects.requireNonNull(fallbackEditorIds, "fallbackEditorIds"));
    }

    /** Select an editor for a single content type (or reflective if it is {@code null}/blank/unregistered). */
    public EditorSelection select(String contentTypeId) {
        return select(contentTypeId == null ? List.of() : List.of(contentTypeId));
    }

    /**
     * Select an editor given the model's content-type ids, most-specific first. Returns the most specific
     * purpose-built editor; otherwise the reflective editor.
     */
    public EditorSelection select(List<String> contentTypeIdsMostSpecificFirst) {
        if (contentTypeIdsMostSpecificFirst != null) {
            for (String contentTypeId : contentTypeIdsMostSpecificFirst) {
                if (contentTypeId == null || contentTypeId.isBlank()) {
                    continue;
                }
                Optional<String> editorId = registry.editorForContentType(contentTypeId);
                if (editorId.isPresent() && !fallbackEditorIds.contains(editorId.get())) {
                    return EditorSelection.registered(editorId.get());
                }
            }
        }
        return EditorSelection.reflectiveFallback();
    }
}
