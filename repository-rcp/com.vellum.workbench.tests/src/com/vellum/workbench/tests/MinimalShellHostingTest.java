package com.vellum.workbench.tests;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.vellum.workbench.minimal.EditorPerspectiveFactory;
import com.vellum.workbench.minimal.MinimalActionBarAdvisor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.jface.action.IContributionItem;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.ui.IFolderLayout;
import org.eclipse.ui.IPageLayout;
import org.junit.Test;

/**
 * Verifies that the minimal shell (VellumShell) hosts the three server views and offers a Connect host, without
 * launching the minimal product (the SWTBot harness runs in the full-app product). {@link EditorPerspectiveFactory} is
 * driven against a recording {@link IPageLayout} proxy to capture the view ids it places, and
 * {@link MinimalActionBarAdvisor#createVellumMenu()} is inspected for the {@code com.vellum.workbench.menu} id and the
 * {@code share}/{@code sync} anchors the ui bundle's Connect/Commit contributions target.
 */
public final class MinimalShellHostingTest {

    private static final String MODEL_REPOSITORIES = "com.vellum.workbench.ui.modelRepositories";
    private static final String HISTORY_BROWSER = "com.vellum.workbench.ui.historyBrowser";
    private static final String PERMISSIONS = "com.vellum.workbench.ui.permissions";
    private static final String MODEL_EXPLORER = "com.vellum.workbench.ui.modelExplorer";

    @Test
    public void perspectivePlacesTheThreeServerViewsAndTheModelExplorer() {
        LayoutRecorder recorder = new LayoutRecorder();
        IPageLayout layout = (IPageLayout) Proxy.newProxyInstance(
                IPageLayout.class.getClassLoader(), new Class<?>[] {IPageLayout.class}, recorder);

        new EditorPerspectiveFactory().createInitialLayout(layout);

        assertTrue("Model Explorer is placed", recorder.placed.contains(MODEL_EXPLORER));
        assertTrue("Model Repositories is placed", recorder.placed.contains(MODEL_REPOSITORIES));
        assertTrue("History Browser is placed", recorder.placed.contains(HISTORY_BROWSER));
        assertTrue("Permissions is placed", recorder.placed.contains(PERMISSIONS));
    }

    @Test
    public void vellumMenuHostsTheConnectContributions() {
        MenuManager vellum = MinimalActionBarAdvisor.createVellumMenu();

        assertTrue("menu id matches the ui bundle's contribution location (menu:com.vellum.workbench.menu)",
                "com.vellum.workbench.menu".equals(vellum.getId()));
        assertNotNull("the 'share' anchor (Connect/Disconnect/Checkout/Share land here)", vellum.find("share"));
        assertNotNull("the 'sync' anchor (Commit/Update/Sync/Real-time land here)", vellum.find("sync"));
    }

    @Test
    public void vellumMenuOmitsTheLocalAnchorSoNoLocalServerLeaks() {
        // The shared feature carries the app bundle, so Start/Stop Local Vellum is contributed to ?after=local; the
        // shell drops that anchor because its advisor never reaps/stops a Local Vellum. No 'local' anchor ⇒ hidden.
        MenuManager vellum = MinimalActionBarAdvisor.createVellumMenu();
        boolean hasLocal = false;
        for (IContributionItem item : vellum.getItems()) {
            if ("local".equals(item.getId())) {
                hasLocal = true;
            }
        }
        assertTrue("no 'local' anchor in the shell's Vellum menu", !hasLocal);
    }

    /** Records the view ids passed to addView / addPlaceholder / addShowViewShortcut on the page and its folders. */
    private static final class LayoutRecorder implements InvocationHandler {

        final List<String> placed = new ArrayList<>();
        private IFolderLayout folderProxy;

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            switch (name) {
                case "getEditorArea" -> {
                    return "editorArea";
                }
                case "createFolder", "createPlaceholderFolder" -> {
                    return folderProxy();
                }
                case "addView", "addPlaceholder", "addStandaloneView", "addShowViewShortcut" -> {
                    if (args != null && args.length >= 1 && args[0] instanceof String id) {
                        placed.add(id);
                    }
                }
                default -> { /* fall through to a type-appropriate default below */ }
            }
            Class<?> returnType = method.getReturnType();
            if (returnType == boolean.class) {
                return false;
            }
            if (returnType == int.class) {
                return 0;
            }
            if (returnType == float.class) {
                return 0f;
            }
            return null;
        }

        private IFolderLayout folderProxy() {
            if (folderProxy == null) {
                folderProxy = (IFolderLayout) Proxy.newProxyInstance(
                        IFolderLayout.class.getClassLoader(), new Class<?>[] {IFolderLayout.class}, this);
            }
            return folderProxy;
        }
    }
}
