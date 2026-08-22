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
 * The shell opts into only {@link Capability#WORKSPACE}; the background services (auto-update, sync engine, presence,
 * join-diagnostics) and the Local Vellum lifecycle the full app also enables are deliberately left off — that is what
 * makes this the <em>minimal</em> shell. A model is opened through the Model Explorer's <em>Open Model</em>
 * (contributed by the ui/emf bundles present in the runtime configuration); the reflective editor it opens then fills
 * the Properties and Outline views. Adding a capability here (e.g. to host the server views live) is a one-line change
 * to the {@code of(...)} set.
 */
public final class MinimalWorkbenchAdvisor extends WorkbenchAdvisor {

    /** The minimal profile: restore/publish/persist the workspace, nothing else. Shares the full app's code path. */
    private final WorkbenchBootstrap bootstrap = WorkbenchBootstrap.of(Capability.WORKSPACE);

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
