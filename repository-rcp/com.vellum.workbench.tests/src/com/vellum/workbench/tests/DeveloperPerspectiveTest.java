package com.vellum.workbench.tests;

import com.vellum.workbench.dev.ClientHealthView;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.ui.IViewReference;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.WorkbenchException;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * The Developer perspective (M10; drill-down {@code vellum-rcp-developer-perspective.md}) lays out the diagnostics
 * views: the Change-Package Inspector, the Sync Trace, the Server Status and Client Health. Switching to it must
 * open all four. Restores the Modeling perspective afterwards so the shared workbench is left as the other test
 * classes expect.
 *
 * <p>The perspective is opened through {@link IWorkbench#showPerspective} on the UI thread, not via SWTBot's
 * {@code perspectiveByLabel}/{@code perspectiveById}: both of those route through an SWTBot helper that indexes the
 * window's open-perspective list and throws {@code IndexOutOfBoundsException} when it is momentarily empty (as it is
 * right after the previous test class resets the workbench). The platform API opens the perspective directly by id.
 */
public class DeveloperPerspectiveTest extends WorkbenchBotTest {

    private static final String DEVELOPER_PERSPECTIVE_ID = "com.vellum.workbench.dev.perspective.developer";
    private static final String MODELING_PERSPECTIVE_ID = "com.vellum.workbench.app.perspective.modeling";
    private static final String CLIENT_HEALTH_VIEW_ID = ClientHealthView.ID;

    @BeforeClass
    public static void openDeveloperPerspective() {
        showPerspective(DEVELOPER_PERSPECTIVE_ID);
    }

    @AfterClass
    public static void restoreModelingPerspective() {
        showPerspective(MODELING_PERSPECTIVE_ID);
    }

    private static void showPerspective(String perspectiveId) {
        onUiThread(() -> {
            IWorkbench workbench = PlatformUI.getWorkbench();
            try {
                workbench.showPerspective(perspectiveId, workbench.getActiveWorkbenchWindow());
            } catch (WorkbenchException e) {
                throw new IllegalStateException("Could not open perspective " + perspectiveId, e);
            }
        });
    }

    /**
     * Forces the Client Health view to actually build its controls, which the test above does not.
     *
     * <p>{@code viewByTitle} resolves a view <em>reference</em>, and a reference exists as soon as the perspective
     * lists the view — before the part class has been loaded, let alone {@code createPartControl} run. So a view
     * whose construction throws passes the assertion above. {@code getView(true)} instantiates it, and the platform
     * substitutes an error part when construction fails, so asking what came back is the difference between
     * "the layout mentions it" and "it works".
     */
    @Test
    public void clientHealthViewBuildsItsControls() {
        Object part = onUiThread((Result<Object>) () -> {
            IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
            IViewReference reference = page.findViewReference(CLIENT_HEALTH_VIEW_ID);
            assertNotNull("the Client Health view is in the Developer perspective", reference);
            return reference.getView(true);
        });
        assertTrue("the view part was constructed, not replaced by the platform's error part: " + part,
                part instanceof ClientHealthView);
    }

    @Test
    public void developerPerspectiveShowsTheDiagnosticsViews() {
        assertNotNull("Change-Package Inspector", bot.viewByTitle("Change-Package Inspector"));
        assertNotNull("Sync Trace", bot.viewByTitle("Sync Trace"));
        assertNotNull("Server Status", bot.viewByTitle("Server Status"));
        assertNotNull("Client Health", bot.viewByTitle("Client Health"));
    }
}
