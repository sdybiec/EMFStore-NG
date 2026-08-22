package com.vellum.workbench.minimal;

import org.eclipse.ui.IFolderLayout;
import org.eclipse.ui.IPageLayout;
import org.eclipse.ui.IPerspectiveFactory;

/**
 * The single perspective of the minimal shell: the editor area in the centre, the Vellum repository views on the left
 * (Model Explorer + Model Repositories) and along the bottom (Properties, Outline, History Browser, Permissions). The
 * Properties view is the payoff for the editor — when the reflective EMF editor is active it supplies an
 * {@code ExtendedPropertySheetPage} (with cell editors) through {@code getAdapter(IPropertySheetPage.class)}, which this
 * view hosts for free. The three server views (Model Repositories / History Browser / Permissions) are the same ones
 * the full Vellum Workbench hosts; they are contributed by {@code com.vellum.workbench.ui} and referenced here by id
 * (no compile dependency), and light up once a session is published through the shell's Vellum ▸ Connect action.
 */
public final class EditorPerspectiveFactory implements IPerspectiveFactory {

    public static final String ID = "com.vellum.workbench.minimal.editorPerspective";

    // All contributed by com.vellum.workbench.ui, referenced by id only (no compile dependency).
    private static final String MODEL_EXPLORER = "com.vellum.workbench.ui.modelExplorer";
    private static final String MODEL_REPOSITORIES = "com.vellum.workbench.ui.modelRepositories";
    private static final String HISTORY_BROWSER = "com.vellum.workbench.ui.historyBrowser";
    private static final String PERMISSIONS = "com.vellum.workbench.ui.permissions";

    @Override
    public void createInitialLayout(IPageLayout layout) {
        String editorArea = layout.getEditorArea();
        layout.setEditorAreaVisible(true);

        // Left: the two tree views — pick a model to open (Model Explorer) and browse the connected servers (Model
        // Repositories). Model Repositories stays empty until Vellum ▸ Connect publishes a session.
        IFolderLayout left = layout.createFolder("left", IPageLayout.LEFT, 0.22f, editorArea);
        left.addView(MODEL_EXPLORER);
        left.addView(MODEL_REPOSITORIES);

        // Bottom: the editor's property sheet + outline, plus the project-scoped server views. Permissions is a
        // placeholder (materialized on demand — e.g. from Model Repositories' Permissions… action), matching the full
        // workbench's Modeling perspective.
        IFolderLayout bottom = layout.createFolder("bottom", IPageLayout.BOTTOM, 0.65f, editorArea);
        bottom.addView(IPageLayout.ID_PROP_SHEET);   // org.eclipse.ui.views.PropertySheet — the EMF property sheet host
        bottom.addPlaceholder(IPageLayout.ID_OUTLINE);
        bottom.addView(HISTORY_BROWSER);
        bottom.addPlaceholder(PERMISSIONS);

        layout.addShowViewShortcut(MODEL_EXPLORER);
        layout.addShowViewShortcut(MODEL_REPOSITORIES);
        layout.addShowViewShortcut(HISTORY_BROWSER);
        layout.addShowViewShortcut(PERMISSIONS);
        layout.addShowViewShortcut(IPageLayout.ID_PROP_SHEET);
        layout.addShowViewShortcut(IPageLayout.ID_OUTLINE);
    }
}
