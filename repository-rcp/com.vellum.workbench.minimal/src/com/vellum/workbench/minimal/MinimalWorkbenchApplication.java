package com.vellum.workbench.minimal;

import com.vellum.workbench.ui.WorkspaceLock;
import java.util.Optional;
import org.eclipse.core.runtime.Platform;
import org.eclipse.equinox.app.IApplication;
import org.eclipse.equinox.app.IApplicationContext;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.osgi.service.datalocation.Location;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.PlatformUI;

/**
 * The RCP entry point of the minimal model-editor shell (design note {@code vellum-plain-swt.html}, option B1). It does
 * the one thing that unlocks the workbench-coupled EMF.Edit UI: creates the display and runs the Eclipse workbench under
 * {@link MinimalWorkbenchAdvisor}. Once this is running, {@code PlatformUI.getWorkbench()} succeeds, so the reflective
 * EMF editor's {@code ExtendedPropertySheetPage} (cell editors), the Properties/Outline views, and the retargetable
 * Undo/Cut/Copy/Paste/CreateChild actions all work verbatim — the pieces the plain-SWT {@code vellum-sdk-emf-swt-editor}
 * has to reimplement.
 */
public final class MinimalWorkbenchApplication implements IApplication {

    @Override
    public Object start(IApplicationContext context) {
        Display display = PlatformUI.createDisplay();
        // Same rule as the full workbench: one running instance per workspace (WorkspaceLock).
        Location instance = Platform.getInstanceLocation();
        Optional<WorkspaceLock.Refusal> refused = WorkspaceLock.acquire(instance);
        if (refused.isPresent()) {
            System.err.println("[vellum] " + refused.get().title() + ": " + refused.get().message());
            MessageDialog.openError(null, refused.get().title(), refused.get().message());
            display.dispose();
            return IApplication.EXIT_OK;
        }
        try {
            int code = PlatformUI.createAndRunWorkbench(display, new MinimalWorkbenchAdvisor());
            return code == PlatformUI.RETURN_RESTART ? IApplication.EXIT_RESTART : IApplication.EXIT_OK;
        } finally {
            display.dispose();
            WorkspaceLock.release(instance);
        }
    }

    @Override
    public void stop() {
        if (!PlatformUI.isWorkbenchRunning()) {
            return;
        }
        final IWorkbench workbench = PlatformUI.getWorkbench();
        final Display display = workbench.getDisplay();
        display.syncExec(() -> {
            if (!display.isDisposed()) {
                workbench.close();
            }
        });
    }
}
