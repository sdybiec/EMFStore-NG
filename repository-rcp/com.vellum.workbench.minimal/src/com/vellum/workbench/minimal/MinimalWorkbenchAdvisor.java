package com.vellum.workbench.minimal;

import com.vellum.workbench.ui.WorkbenchBootstrap;
import com.vellum.workbench.ui.WorkbenchBootstrap.Capability;

import org.eclipse.ui.application.IWorkbenchConfigurer;
import org.eclipse.ui.application.IWorkbenchWindowConfigurer;
import org.eclipse.ui.application.WorkbenchAdvisor;
import org.eclipse.ui.application.WorkbenchWindowAdvisor;

/**
 * The workbench lifecycle for the minimal shell: one perspective, no save/restore, and — through the shared
 * {@link WorkbenchBootstrap} — the same SDK-backed workspace step {@code com.vellum.workbench.app.WorkbenchAdvisor}
 * runs, restoring the local {@code WorkspaceView} and publishing it to the UI layer (and persisting it on shutdown).
 * The shell is a connected-lite client: it opts into {@link Capability#WORKSPACE} plus the session-following services
 * ({@link Capability#AUTO_UPDATE}, {@link Capability#SYNC_ENGINE}, {@link Capability#PRESENCE}) so the hosted server
 * views (Model Repositories / History Browser / Permissions) and the Model Explorer's sync/presence decorations behave
 * exactly as in the full workbench once the user connects through Vellum ▸ Connect. Only the full app's Local Vellum
 * lifecycle and {@link Capability#JOIN_DIAGNOSTICS} (whose diagnostics view the shell does not host) are left off — that
 * is what keeps this the leaner shell. A model is opened through the Model Explorer's <em>Open Model</em> (contributed
 * by the ui/emf bundles present in the runtime configuration); the reflective editor it opens then fills the Properties
 * and Outline views.
 */
public final class MinimalWorkbenchAdvisor extends WorkbenchAdvisor {

    /**
     * The connected-lite profile: restore/publish/persist the workspace and run the session-following services
     * (auto-update, sync engine, presence) so the hosted server views are live once connected. Local Vellum and
     * join-diagnostics stay app-only. Shares the full app's code path via {@link WorkbenchBootstrap}.
     */
    private final WorkbenchBootstrap bootstrap = WorkbenchBootstrap.of(
            Capability.WORKSPACE, Capability.AUTO_UPDATE, Capability.SYNC_ENGINE, Capability.PRESENCE);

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
        // Make the shell Vellum-aware through the shared bootstrap: restore the SDK-backed workspace from the instance
        // area and publish it, so the reflective EMF editor materializes checkouts from it (recorder/command-stack
        // wiring unchanged).
        bootstrap.start();
    }

    @Override
    public boolean preShutdown() {
        bootstrap.stop(); // persist the workspace so edits made in the shell survive a restart
        return true;
    }
}
