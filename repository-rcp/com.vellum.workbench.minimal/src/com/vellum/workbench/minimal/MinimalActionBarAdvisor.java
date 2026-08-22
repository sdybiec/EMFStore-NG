package com.vellum.workbench.minimal;

import org.eclipse.jface.action.GroupMarker;
import org.eclipse.jface.action.IMenuManager;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.action.Separator;
import org.eclipse.ui.IWorkbenchActionConstants;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.actions.ActionFactory;
import org.eclipse.ui.actions.ActionFactory.IWorkbenchAction;
import org.eclipse.ui.application.ActionBarAdvisor;
import org.eclipse.ui.application.IActionBarConfigurer;

/**
 * The minimal shell's menu bar. It carries only what the model editor needs, and nothing else:
 *
 * <ul>
 *   <li>an <b>Edit</b> menu holding the retargetable global actions (Undo/Redo/Cut/Copy/Paste/Delete/Select&nbsp;All)
 *       — the {@code EditingDomainActionBarContributor} of the active model editor retargets these to its command
 *       stack, which is why the window advisor keeps the menu bar at all;</li>
 *   <li>a top-level <b>{@code additions}</b> group marker — the anchor an editor's action-bar contributor targets with
 *       {@code menuBar.insertAfter("additions", …)}. The reflective model editor's contributor
 *       ({@code ReflectiveModelEditorActionBarContributor}) uses it to drop its <b>Model &rArr; New&nbsp;Child /
 *       New&nbsp;Sibling</b> submenu into the menu bar. Without this marker that insert throws and the submenu never
 *       appears (the tree context menu, which builds its own groups, is unaffected).</li>
 * </ul>
 *
 * <p>This is the deliberately trimmed counterpart of the full app's {@code VellumActionBarAdvisor}: no File/Vellum/
 * Window/Help menus, no status line — just enough structure for the EMF editor's contributed menus (New Child /
 * New Sibling) and retargeted edit actions to land, matching the full workbench.
 */
public final class MinimalActionBarAdvisor extends ActionBarAdvisor {

    private IWorkbenchAction undoAction;
    private IWorkbenchAction redoAction;
    private IWorkbenchAction cutAction;
    private IWorkbenchAction copyAction;
    private IWorkbenchAction pasteAction;
    private IWorkbenchAction deleteAction;
    private IWorkbenchAction selectAllAction;
    private IWorkbenchAction quitAction;

    MinimalActionBarAdvisor(IActionBarConfigurer configurer) {
        super(configurer);
    }

    @Override
    protected void makeActions(IWorkbenchWindow window) {
        // Retargetable/global actions: the active editor's action-bar contributor supplies the real handlers.
        undoAction = register(ActionFactory.UNDO.create(window));
        redoAction = register(ActionFactory.REDO.create(window));
        cutAction = register(ActionFactory.CUT.create(window));
        copyAction = register(ActionFactory.COPY.create(window));
        pasteAction = register(ActionFactory.PASTE.create(window));
        deleteAction = register(ActionFactory.DELETE.create(window));
        selectAllAction = register(ActionFactory.SELECT_ALL.create(window));
        quitAction = register(ActionFactory.QUIT.create(window));
    }

    @Override
    protected void fillMenuBar(IMenuManager menuBar) {
        menuBar.add(createEditMenu());
        menuBar.add(createVellumMenu());
        // The editor action-bar contributor inserts its own top-level menu here — the reflective editor's
        // "Model" submenu (New Child / New Sibling) via insertAfter("additions", …). Required for that submenu to show.
        menuBar.add(new GroupMarker(IWorkbenchActionConstants.MB_ADDITIONS));
    }

    /**
     * The Vellum menu — the Connect host for the hosted server views. It is a bare {@link MenuManager} with the id
     * {@code com.vellum.workbench.menu} so the {@code ui} bundle's {@code menu:com.vellum.workbench.menu} contributions
     * land here with their existing enablement gates ({@code isConnected} etc.): Connect/Disconnect/Reconnect/Change
     * Password/Checkout/Share under {@code share}, and Commit/Update/Sync/Real-time under {@code sync}.
     *
     * <p>The {@code local} group marker is deliberately omitted. The shared feature carries {@code
     * com.vellum.workbench.app}, so its {@code ?after=local} contribution (Start/Stop Local Vellum) is registered — but
     * this shell runs {@link MinimalWorkbenchAdvisor}, not the app advisor, so it neither reaps a leaked Local Vellum
     * nor stops one on shutdown. Without the {@code local} anchor those items simply do not appear, keeping the shell a
     * remote-connect-only client with no local-server child JVM to leak. {@code history}/{@code admin} are reserved
     * anchors (their actions surface on the views' context menus, not this menu).
     */
    public static MenuManager createVellumMenu() {
        MenuManager vellum = new MenuManager("&Vellum", "com.vellum.workbench.menu");
        vellum.add(new GroupMarker("share"));   // Connect/Disconnect/Reconnect/Change Password/Checkout/Share
        vellum.add(new GroupMarker("sync"));    // Commit/Update/Sync, Real-time toggle
        vellum.add(new GroupMarker("history")); // reserved
        vellum.add(new GroupMarker("admin"));   // reserved
        return vellum;
    }

    private MenuManager createEditMenu() {
        MenuManager edit = new MenuManager("&Edit", IWorkbenchActionConstants.M_EDIT);
        edit.add(undoAction);
        edit.add(redoAction);
        edit.add(new Separator());
        edit.add(cutAction);
        edit.add(copyAction);
        edit.add(pasteAction);
        edit.add(deleteAction);
        edit.add(new Separator());
        edit.add(selectAllAction);
        edit.add(new Separator());
        edit.add(quitAction);
        // The editor contributor's menuAboutToShow / contributeToMenu also target this Edit-menu additions group.
        edit.add(new Separator(IWorkbenchActionConstants.MB_ADDITIONS));
        return edit;
    }

    /** Registers an action for automatic disposal and returns it. */
    private IWorkbenchAction register(IWorkbenchAction action) {
        super.register(action);
        return action;
    }
}
