package com.vellum.workbench.app;

import org.eclipse.jface.action.GroupMarker;
import org.eclipse.jface.action.IMenuManager;
import org.eclipse.jface.action.IStatusLineManager;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.action.Separator;
import org.eclipse.ui.IWorkbenchActionConstants;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.actions.ActionFactory;
import org.eclipse.ui.actions.ActionFactory.IWorkbenchAction;
import org.eclipse.ui.actions.ContributionItemFactory;
import org.eclipse.ui.application.ActionBarAdvisor;
import org.eclipse.ui.application.IActionBarConfigurer;

/**
 * Builds the workbench menu bar (drill-down {@code vellum-rcp-scaffolding-and-shell.md} §5, §9). The standard menus
 * (File / Edit / Window / Help) carry the familiar workbench actions via {@link ActionFactory} — Exit, Undo/Redo,
 * Show&nbsp;View, Open&nbsp;Perspective, Preferences, About — so the shell feels complete; the domain actions
 * (Share, Checkout, Commit, Update, …) are contributed as commands into the {@code Vellum} menu, its toolbar, and the
 * view context menus by the feature bundles, so the shell never changes when a sync feature lands. Each standard menu
 * carries an {@code additions} group marker so those command contributions have an anchor.
 */
public final class VellumActionBarAdvisor extends ActionBarAdvisor {

    private IWorkbenchWindow window;

    // Retargetable/global workbench actions, created once and auto-disposed by the ActionBarAdvisor.
    private IWorkbenchAction saveAction;
    private IWorkbenchAction quitAction;
    private IWorkbenchAction undoAction;
    private IWorkbenchAction redoAction;
    private IWorkbenchAction preferencesAction;
    private IWorkbenchAction aboutAction;

    public VellumActionBarAdvisor(IActionBarConfigurer configurer) {
        super(configurer);
    }

    @Override
    protected void makeActions(IWorkbenchWindow window) {
        this.window = window;
        saveAction = register(ActionFactory.SAVE.create(window));
        quitAction = register(ActionFactory.QUIT.create(window));
        undoAction = register(ActionFactory.UNDO.create(window));
        redoAction = register(ActionFactory.REDO.create(window));
        preferencesAction = register(ActionFactory.PREFERENCES.create(window));
        aboutAction = register(ActionFactory.ABOUT.create(window));
    }

    @Override
    protected void fillMenuBar(IMenuManager menuBar) {
        menuBar.add(createFileMenu());
        menuBar.add(createEditMenu());
        menuBar.add(createVellumMenu());
        // Menu-bar "additions" anchor: an editor's action-bar contributor inserts its own top-level menu here
        // (e.g. a generated EMF editor's contributeToMenu does menuBar.insertAfter("additions", …)). Without this
        // group marker that insert throws "can't find IDadditions" and the editor fails to open. Placed before
        // Window/Help by Eclipse convention, so an editor menu lands between the app menus and Window.
        menuBar.add(new GroupMarker(IWorkbenchActionConstants.MB_ADDITIONS));
        menuBar.add(createWindowMenu());
        menuBar.add(createHelpMenu());
    }

    /**
     * The offline-first connection indicator (ADR 0006, Phase 1): a live status-bar badge — Online / Offline /
     * Reconnecting / Session expired / Not connected — so connectivity and session health are always visible instead
     * of only surfacing as an error. Persistent across perspectives, it observes the connection's state machines.
     */
    @Override
    protected void fillStatusLine(IStatusLineManager statusLine) {
        statusLine.add(new ConnectionStatusItem());
    }

    private MenuManager createFileMenu() {
        MenuManager file = new MenuManager("&File", IWorkbenchActionConstants.M_FILE);
        file.add(saveAction);
        file.add(new Separator());
        // The EMF onboarding actions (Import Model, Register Metamodel) contribute here via menu:file?after=additions.
        file.add(new GroupMarker(IWorkbenchActionConstants.MB_ADDITIONS));
        file.add(new Separator());
        file.add(quitAction);
        return file;
    }

    private MenuManager createEditMenu() {
        MenuManager edit = new MenuManager("&Edit", IWorkbenchActionConstants.M_EDIT);
        edit.add(undoAction);
        edit.add(redoAction);
        edit.add(new Separator(IWorkbenchActionConstants.MB_ADDITIONS));
        return edit;
    }

    private MenuManager createVellumMenu() {
        MenuManager vellum = new MenuManager("&Vellum", "com.vellum.workbench.menu");
        // Command contributions (server/share/checkout/commit/update/compare/realtime) target these groups.
        vellum.add(new GroupMarker("local"));   // M3 Start/Stop Local Vellum, Connect/Disconnect
        vellum.add(new GroupMarker("share"));   // M4 Share/Checkout/Delete
        vellum.add(new GroupMarker("sync"));    // M5 Commit/Update, realtime toggle
        vellum.add(new GroupMarker("history")); // M7 Compare
        vellum.add(new GroupMarker("admin"));   // M8 Permissions, M2 metamodels
        return vellum;
    }

    private MenuManager createWindowMenu() {
        MenuManager menu = new MenuManager("&Window", IWorkbenchActionConstants.M_WINDOW);

        MenuManager showView = new MenuManager("Show &View");
        showView.add(ContributionItemFactory.VIEWS_SHORTLIST.create(window));
        menu.add(showView);

        MenuManager openPerspective = new MenuManager("Open &Perspective");
        openPerspective.add(ContributionItemFactory.PERSPECTIVES_SHORTLIST.create(window));
        menu.add(openPerspective);

        menu.add(new Separator());
        menu.add(new GroupMarker(IWorkbenchActionConstants.MB_ADDITIONS));
        menu.add(new Separator());
        menu.add(preferencesAction);
        return menu;
    }

    private MenuManager createHelpMenu() {
        MenuManager help = new MenuManager("&Help", IWorkbenchActionConstants.M_HELP);
        help.add(new GroupMarker(IWorkbenchActionConstants.MB_ADDITIONS));
        help.add(new Separator());
        help.add(aboutAction);
        return help;
    }

    /** Registers an action for automatic disposal and returns it (a small fluent helper over {@code register}). */
    private IWorkbenchAction register(IWorkbenchAction action) {
        super.register(action);
        return action;
    }
}
