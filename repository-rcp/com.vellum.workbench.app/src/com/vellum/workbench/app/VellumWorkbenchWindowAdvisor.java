package com.vellum.workbench.app;

import org.eclipse.swt.graphics.Point;
import org.eclipse.ui.application.ActionBarAdvisor;
import org.eclipse.ui.application.IActionBarConfigurer;
import org.eclipse.ui.application.IWorkbenchWindowConfigurer;
import org.eclipse.ui.application.WorkbenchWindowAdvisor;

/**
 * Window chrome for the workbench (drill-down {@code vellum-rcp-scaffolding-and-shell.md} §5): title, initial
 * size, and the menu/status/cool bars. Behaviour lives in views and handlers, not here.
 */
public final class VellumWorkbenchWindowAdvisor extends WorkbenchWindowAdvisor {

    public VellumWorkbenchWindowAdvisor(IWorkbenchWindowConfigurer configurer) {
        super(configurer);
    }

    @Override
    public void preWindowOpen() {
        IWorkbenchWindowConfigurer configurer = getWindowConfigurer();
        configurer.setInitialSize(new Point(1100, 760));
        configurer.setShowMenuBar(true);
        configurer.setShowStatusLine(true);
        configurer.setShowCoolBar(true);
        configurer.setShowProgressIndicator(true);
        configurer.setTitle("Vellum Workbench");
    }

    @Override
    public ActionBarAdvisor createActionBarAdvisor(IActionBarConfigurer configurer) {
        return new VellumActionBarAdvisor(configurer);
    }
}
