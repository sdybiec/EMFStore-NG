package com.vellum.workbench.minimal;

import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.vellum.workbench.ui.session.WorkbenchSession;

import java.io.File;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.URIUtil;
import org.eclipse.ui.application.IWorkbenchConfigurer;
import org.eclipse.ui.application.IWorkbenchWindowConfigurer;
import org.eclipse.ui.application.WorkbenchAdvisor;
import org.eclipse.ui.application.WorkbenchWindowAdvisor;

/**
 * The workbench lifecycle for the minimal shell: one perspective, no save/restore, and — at {@link #postStartup()} —
 * the single Vellum step {@code com.vellum.workbench.app.WorkbenchAdvisor} also does, restoring the local
 * {@link WorkspaceView} and publishing it to the UI layer. Everything else the full app advisor does (services, menus,
 * local-server lifecycle, auto-update, presence) is deliberately omitted — that is what makes this the <em>minimal</em>
 * shell. A model is opened through the Model Explorer's <em>Open Model</em> (contributed by the ui/emf bundles present
 * in the runtime configuration); the reflective editor it opens then fills the Properties and Outline views.
 */
public final class MinimalWorkbenchAdvisor extends WorkbenchAdvisor {

    @Override
    public String getInitialWindowPerspectiveId() {
        return EditorPerspectiveFactory.ID;
    }

    @Override
    public void initialize(IWorkbenchConfigurer configurer) {
        super.initialize(configurer);
        configurer.setSaveAndRestore(false); // a single-editor shell needs no workbench state persistence
    }

    @Override
    public WorkbenchWindowAdvisor createWorkbenchWindowAdvisor(IWorkbenchWindowConfigurer configurer) {
        return new MinimalWorkbenchWindowAdvisor(configurer);
    }

    @Override
    public void postStartup() {
        // Make the shell Vellum-aware: restore the SDK-backed workspace from the instance area and publish it, so the
        // reflective EMF editor materializes checkouts from it (the recorder/command-stack wiring is unchanged).
        WorkspaceView workspace = WorkspaceView.atRoot(instanceAreaRoot());
        workspace.restore();
        WorkbenchSession.setWorkspaceView(workspace);
    }

    /** The Eclipse instance area (the workbench's workspace root), same resolution as the full app advisor. */
    private static Path instanceAreaRoot() {
        var location = Platform.getInstanceLocation();
        if (location != null && location.getURL() != null) {
            try {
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
