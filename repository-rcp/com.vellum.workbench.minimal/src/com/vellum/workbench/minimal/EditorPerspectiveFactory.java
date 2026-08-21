package com.vellum.workbench.minimal;

import org.eclipse.ui.IFolderLayout;
import org.eclipse.ui.IPageLayout;
import org.eclipse.ui.IPerspectiveFactory;

/**
 * The single perspective of the minimal shell: the editor area in the centre, the Model Explorer on the left (to pick a
 * model to open), and the built-in Properties and Outline views around it. The Properties view is the payoff — when the
 * reflective EMF editor is active it supplies an {@code ExtendedPropertySheetPage} (with cell editors) through
 * {@code getAdapter(IPropertySheetPage.class)}, which this view hosts for free.
 */
public final class EditorPerspectiveFactory implements IPerspectiveFactory {

    public static final String ID = "com.vellum.workbench.minimal.editorPerspective";

    /** The Model Explorer contributed by com.vellum.workbench.ui (referenced by id, no compile dependency). */
    private static final String MODEL_EXPLORER = "com.vellum.workbench.ui.modelExplorer";

    @Override
    public void createInitialLayout(IPageLayout layout) {
        String editorArea = layout.getEditorArea();
        layout.setEditorAreaVisible(true);

        layout.addStandaloneView(MODEL_EXPLORER, true, IPageLayout.LEFT, 0.22f, editorArea);

        IFolderLayout bottom = layout.createFolder("bottom", IPageLayout.BOTTOM, 0.65f, editorArea);
        bottom.addView(IPageLayout.ID_PROP_SHEET);   // org.eclipse.ui.views.PropertySheet — the EMF property sheet host
        bottom.addPlaceholder(IPageLayout.ID_OUTLINE);

        layout.addShowViewShortcut(IPageLayout.ID_PROP_SHEET);
        layout.addShowViewShortcut(IPageLayout.ID_OUTLINE);
        layout.addShowViewShortcut(MODEL_EXPLORER);
    }
}
