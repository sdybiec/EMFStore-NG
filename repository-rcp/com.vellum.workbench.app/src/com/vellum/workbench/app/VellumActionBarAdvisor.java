package com.vellum.workbench.app;

import org.eclipse.jface.action.IMenuManager;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.actions.ActionFactory;
import org.eclipse.ui.application.ActionBarAdvisor;
import org.eclipse.ui.application.IActionBarConfigurer;

/**
 * Reserves the menu structure the workbench presents (drill-down {@code vellum-rcp-scaffolding-and-shell.md} §5,
 * §9). The Vellum actions (Share, Checkout, Commit, Update, …) are contributed by later milestones as
 * commands + handlers into the {@code vellum} menu and the navigator context menu, so the shell never changes
 * when a sync feature lands.
 */
public final class VellumActionBarAdvisor extends ActionBarAdvisor {

    public VellumActionBarAdvisor(IActionBarConfigurer configurer) {
        super(configurer);
    }

    @Override
    protected void makeActions(IWorkbenchWindow window) {
        // Retargetable command actions are declared in plugin.xml by feature milestones; nothing to register here.
    }

    @Override
    protected void fillMenuBar(IMenuManager menuBar) {
        menuBar.add(new MenuManager("&File", IActionBarConstants_FILE));
        menuBar.add(new MenuManager("&Edit", IActionBarConstants_EDIT));
        menuBar.add(createVellumMenu());
        menuBar.add(new MenuManager("&Window", IActionBarConstants_WINDOW));
        menuBar.add(new MenuManager("&Help", IActionBarConstants_HELP));
    }

    private static MenuManager createVellumMenu() {
        MenuManager vellum = new MenuManager("&Vellum", "com.vellum.workbench.menu");
        // Command contributions (share/checkout/commit/update/permissions/attach) target this menu id.
        vellum.add(new org.eclipse.jface.action.GroupMarker("local")); // M3 Start/Stop Local Vellum
        vellum.add(new org.eclipse.jface.action.GroupMarker("share"));
        vellum.add(new org.eclipse.jface.action.GroupMarker("sync"));
        vellum.add(new org.eclipse.jface.action.GroupMarker("history"));
        vellum.add(new org.eclipse.jface.action.GroupMarker("admin"));
        return vellum;
    }

    // Standard workbench menu ids (kept as constants to avoid importing IWorkbenchActionConstants everywhere).
    private static final String IActionBarConstants_FILE = "file";
    private static final String IActionBarConstants_EDIT = "edit";
    private static final String IActionBarConstants_WINDOW = "window";
    private static final String IActionBarConstants_HELP = "help";

    // Keep a reference to ActionFactory so future milestones can register standard actions without re-importing.
    @SuppressWarnings("unused")
    private static final ActionFactory[] STANDARD_ACTIONS = {
        ActionFactory.SAVE, ActionFactory.QUIT, ActionFactory.ABOUT
    };
}
