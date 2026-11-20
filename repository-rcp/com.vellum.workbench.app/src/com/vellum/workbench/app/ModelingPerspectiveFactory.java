package com.vellum.workbench.app;

import org.eclipse.ui.IFolderLayout;
import org.eclipse.ui.IPageLayout;
import org.eclipse.ui.IPerspectiveFactory;

/**
 * The default Modeling perspective (drill-down {@code vellum-rcp-scaffolding-and-shell.md} §7; parent spec §4.1):
 * the Model Explorer on the left, the reflective editor area top-right, and a tabbed auxiliary area bottom-right
 * that later milestones populate (Model Repositories, History Browser, contributed views).
 */
public final class ModelingPerspectiveFactory implements IPerspectiveFactory {

    public static final String MODEL_EXPLORER_VIEW = "com.vellum.workbench.ui.modelExplorer";
    public static final String MODEL_REPOSITORIES_VIEW = "com.vellum.workbench.ui.modelRepositories";
    public static final String HISTORY_BROWSER_VIEW = "com.vellum.workbench.ui.historyBrowser";
    public static final String PERMISSIONS_VIEW = "com.vellum.workbench.ui.permissions";
    public static final String COLLABORATORS_VIEW = "com.vellum.workbench.ui.collaborators";
    public static final String DEVELOPER_PERSPECTIVE_ID = "com.vellum.workbench.dev.perspective.developer";

    @Override
    public void createInitialLayout(IPageLayout layout) {
        String editorArea = layout.getEditorArea();
        layout.setEditorAreaVisible(true);

        IFolderLayout left = layout.createFolder("left", IPageLayout.LEFT, 0.24f, editorArea);
        left.addView(MODEL_EXPLORER_VIEW);

        // Who else is here, under the tree it points into: a person's place is revealed in the Model Explorer above.
        IFolderLayout people = layout.createFolder("people", IPageLayout.BOTTOM, 0.72f, "left");
        people.addView(COLLABORATORS_VIEW);

        IFolderLayout auxiliary = layout.createFolder("auxiliary", IPageLayout.BOTTOM, 0.62f, editorArea);
        auxiliary.addView(MODEL_REPOSITORIES_VIEW);
        auxiliary.addView(HISTORY_BROWSER_VIEW);
        auxiliary.addPlaceholder(PERMISSIONS_VIEW);
        auxiliary.addPlaceholder("org.eclipse.ui.views.PropertySheet");

        layout.addShowViewShortcut(MODEL_EXPLORER_VIEW);
        layout.addShowViewShortcut(MODEL_REPOSITORIES_VIEW);
        layout.addShowViewShortcut(HISTORY_BROWSER_VIEW);
        layout.addShowViewShortcut(PERMISSIONS_VIEW);
        layout.addShowViewShortcut(COLLABORATORS_VIEW);
        layout.addShowViewShortcut("org.eclipse.ui.views.PropertySheet");
        // Offer a jump to the M10 Developer perspective (declared by the dev bundle) from the perspective bar.
        layout.addPerspectiveShortcut(DEVELOPER_PERSPECTIVE_ID);
    }
}
