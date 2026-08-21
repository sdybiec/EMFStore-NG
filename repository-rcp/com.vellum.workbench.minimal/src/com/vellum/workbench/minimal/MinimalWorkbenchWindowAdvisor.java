package com.vellum.workbench.minimal;

import org.eclipse.swt.graphics.Point;
import org.eclipse.ui.application.IWorkbenchWindowConfigurer;
import org.eclipse.ui.application.WorkbenchWindowAdvisor;

/**
 * Strips the window chrome to the minimum for a single-editor shell: no toolbar (cool bar), status line, progress
 * indicator, or perspective bar — just the menu bar (kept so the editor's retargetable Edit menu, Undo/Cut/Copy/Paste,
 * has somewhere to land) over the editor area and its views.
 */
public final class MinimalWorkbenchWindowAdvisor extends WorkbenchWindowAdvisor {

    MinimalWorkbenchWindowAdvisor(IWorkbenchWindowConfigurer configurer) {
        super(configurer);
    }

    @Override
    public void preWindowOpen() {
        IWorkbenchWindowConfigurer configurer = getWindowConfigurer();
        configurer.setInitialSize(new Point(1100, 750));
        configurer.setShowCoolBar(false);
        configurer.setShowStatusLine(false);
        configurer.setShowProgressIndicator(false);
        configurer.setShowPerspectiveBar(false);
        configurer.setTitle("Vellum Model Editor");
    }
}
