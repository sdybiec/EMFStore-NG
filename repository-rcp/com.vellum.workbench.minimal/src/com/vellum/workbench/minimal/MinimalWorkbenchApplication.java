package com.vellum.workbench.minimal;

import org.eclipse.equinox.app.IApplication;
import org.eclipse.equinox.app.IApplicationContext;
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
        try {
            int code = PlatformUI.createAndRunWorkbench(display, new MinimalWorkbenchAdvisor());
            return code == PlatformUI.RETURN_RESTART ? IApplication.EXIT_RESTART : IApplication.EXIT_OK;
        } finally {
            display.dispose();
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
