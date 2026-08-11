package com.vellum.workbench.app;

import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import com.vellum.workbench.ui.AutoUpdateService;
import com.vellum.workbench.ui.WorkbenchSession;
import java.io.File;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.URIUtil;
import org.eclipse.ui.application.IWorkbenchConfigurer;
import org.eclipse.ui.application.IWorkbenchWindowConfigurer;
import org.eclipse.ui.application.WorkbenchWindowAdvisor;

/**
 * Configures the workbench lifecycle (drill-down {@code vellum-rcp-scaffolding-and-shell.md} §5, §8): the initial
 * perspective, save-and-restore, and — at {@link #postStartup()} — restoring the SDK-backed
 * {@link WorkspaceModel} from the Eclipse instance area and publishing it to the UI layer.
 */
public final class WorkbenchAdvisor extends org.eclipse.ui.application.WorkbenchAdvisor {

    public static final String MODELING_PERSPECTIVE_ID = "com.vellum.workbench.app.perspective.modeling";

    @Override
    public String getInitialWindowPerspectiveId() {
        return MODELING_PERSPECTIVE_ID;
    }

    @Override
    public void initialize(IWorkbenchConfigurer configurer) {
        super.initialize(configurer);
        configurer.setSaveAndRestore(true);
    }

    @Override
    public WorkbenchWindowAdvisor createWorkbenchWindowAdvisor(IWorkbenchWindowConfigurer configurer) {
        return new VellumWorkbenchWindowAdvisor(configurer);
    }

    @Override
    public void postStartup() {
        WorkspaceModel model = WorkspaceModel.atRoot(instanceAreaRoot());
        model.restore();
        WorkbenchSession.setWorkspaceModel(model);
        AutoUpdateService.get().start(); // realtime auto-update: watch checked-out projects for remote commits
    }

    @Override
    public boolean preShutdown() {
        AutoUpdateService.get().shutdown(); // stop the SSE watchers before the workbench and its display go away
        WorkspaceModel model = WorkbenchSession.workspaceModel();
        if (model != null && model.isLoaded()) {
            model.persist();
        }
        LocalServer.stopIfRunning(); // don't leak the bundled Local Vellum child JVM past the workbench
        return true;
    }

    /** The Eclipse instance area is the workbench's workspace root (drill-down §8). */
    private static Path instanceAreaRoot() {
        var location = Platform.getInstanceLocation();
        if (location != null && location.getURL() != null) {
            try {
                // The instance-area URL is a file: URL; convert URL → URI → File so a Windows path
                // ("/C:/…", a leading slash before the drive that Paths.get rejects) and encoded spaces
                // both resolve to a real filesystem path.
                File file = URIUtil.toFile(URIUtil.toURI(location.getURL()));
                if (file != null) {
                    return file.toPath();
                }
            } catch (URISyntaxException malformed) {
                // fall through to the user-home default
            }
        }
        return Paths.get(System.getProperty("user.home"), ".vellum-workbench", "workspace");
    }
}
