package com.vellum.workbench.dev;

import org.eclipse.ui.IFolderLayout;
import org.eclipse.ui.IPageLayout;
import org.eclipse.ui.IPerspectiveFactory;

/**
 * The Developer perspective (M10; drill-down {@code vellum-rcp-developer-perspective.md} §1): the same Model Explorer
 * and editor area as the Modeling perspective, but the auxiliary area is swapped for the diagnostic views — the
 * Change-Package Inspector, the Sync Trace, the read-only Server Status, and Client Health. Diagnostics are for
 * persona #2 (developers exercising client/server features); everything these views read is an existing surface,
 * so the perspective adds no server change. It exists as its own perspective so the recorders and pollers run only
 * here and the Modeling perspective pays nothing (§6).
 */
public final class DeveloperPerspectiveFactory implements IPerspectiveFactory {

    public static final String ID = "com.vellum.workbench.dev.perspective.developer";

    public static final String MODEL_EXPLORER_VIEW = "com.vellum.workbench.ui.modelExplorer";
    public static final String CHANGE_PACKAGE_INSPECTOR_VIEW = ChangePackageInspectorView.ID;
    public static final String SYNC_TRACE_VIEW = SyncTraceView.ID;
    public static final String SERVER_STATUS_VIEW = ServerStatusView.ID;
    public static final String CLIENT_HEALTH_VIEW = ClientHealthView.ID;
    public static final String USER_MANAGEMENT_VIEW = UserManagementView.ID;

    @Override
    public void createInitialLayout(IPageLayout layout) {
        String editorArea = layout.getEditorArea();
        layout.setEditorAreaVisible(true);

        IFolderLayout left = layout.createFolder("left", IPageLayout.LEFT, 0.24f, editorArea);
        left.addView(MODEL_EXPLORER_VIEW);

        IFolderLayout diagnostics = layout.createFolder("diagnostics", IPageLayout.BOTTOM, 0.6f, editorArea);
        diagnostics.addView(CHANGE_PACKAGE_INSPECTOR_VIEW);
        diagnostics.addView(SYNC_TRACE_VIEW);
        diagnostics.addView(SERVER_STATUS_VIEW);
        diagnostics.addView(CLIENT_HEALTH_VIEW);
        diagnostics.addView(USER_MANAGEMENT_VIEW);
        diagnostics.addPlaceholder("org.eclipse.ui.views.PropertySheet");

        layout.addShowViewShortcut(CHANGE_PACKAGE_INSPECTOR_VIEW);
        layout.addShowViewShortcut(SYNC_TRACE_VIEW);
        layout.addShowViewShortcut(SERVER_STATUS_VIEW);
        layout.addShowViewShortcut(CLIENT_HEALTH_VIEW);
        layout.addShowViewShortcut(USER_MANAGEMENT_VIEW);
        layout.addShowViewShortcut(MODEL_EXPLORER_VIEW);

        // Let a developer swap to the Modeling perspective (and back) from the perspective bar.
        layout.addPerspectiveShortcut("com.vellum.workbench.app.perspective.modeling");
    }
}
