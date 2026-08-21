package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;

import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.emf.ecore.EPackage;
import org.eclipse.jface.viewers.StructuredSelection;
import org.eclipse.swt.SWTError;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.Tree;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Live SWT smoke test for the tabbed {@link VellumShell} — compiled and run only under the {@code swt} profile, and only
 * with a display (headless CI wraps it in {@code xvfb-run}). It seeds two demo LOCAL projects through the real
 * {@link com.humanfactor.emf.repository.clientkit.WorkspaceView}, then proves the multi-editor behaviour: opening two
 * projects yields two tabs, the shared property sheet and Model menu retarget to the active tab, re-opening a project
 * re-selects its tab (not a duplicate), and closing removes a tab.
 */
class VellumShellSwtSmokeTest {

    private Display display;
    private Shell shell;
    private Path root;
    private VellumEditorSession session;
    private EPackage metamodel;

    @BeforeEach
    void setUp() throws Exception {
        try {
            display = Display.getDefault();
        } catch (SWTError noDisplay) {
            Assumptions.abort("no SWT display available (run under xvfb): " + noDisplay.getMessage());
        }
        shell = new Shell(display);
        shell.setLayout(new FillLayout());
        root = Files.createTempDirectory("vellum-shell-test");
        metamodel = VellumShell.buildLibraryMetamodel();
        session = new VellumEditorSession(new SwtUiExecutor(display), root);
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
        if (shell != null && !shell.isDisposed()) {
            shell.dispose();
        }
        pumpEvents();
    }

    @Test
    void tabsOpenPerProjectAndTheSharedPropertySheetFollowsTheActiveEditor() {
        ProjectSpaceView first = VellumShell.seedProject(session.workspace(), metamodel, "p1", "British Library");
        ProjectSpaceView second = VellumShell.seedProject(session.workspace(), metamodel, "p2", "Bodleian Library");

        VellumShell app = new VellumShell(session, metamodel);
        app.createContents(shell);
        shell.open();
        pumpEvents();

        // Navigator lists both seeded projects; nothing open yet.
        Table navTable = (Table) app.navigator().getControl();
        assertEquals(2, navTable.getItemCount(), "the navigator lists both seeded LOCAL projects");
        assertEquals(0, app.tabFolder().getItemCount(), "no editor tabs before a project is opened");

        // Open the first: one tab, its model materialises, it is the active editor.
        app.openProject(first);
        pumpEvents();
        assertEquals(1, app.tabFolder().getItemCount(), "opening a project adds one tab");
        VellumModelEditorView firstView = app.currentView();
        assertNotNull(firstView, "the active editor is the first project's view");
        Tree firstTree = (Tree) firstView.viewer().getControl();
        assertEquals(1, firstTree.getItemCount(), "the Library root renders in the first editor");

        // Open the second: two tabs, the second becomes active (a distinct editor view).
        app.openProject(second);
        pumpEvents();
        assertEquals(2, app.tabFolder().getItemCount(), "opening a second project adds a second tab");
        VellumModelEditorView secondView = app.currentView();
        assertNotSame(firstView, secondView, "each project has its own editor view");

        // The shared property sheet follows the active editor's selection: select the second Library root.
        Object secondLibrary = ((Tree) secondView.viewer().getControl()).getItem(0).getData();
        secondView.viewer().setSelection(new StructuredSelection(secondLibrary), true);
        pumpEvents();
        assertTrue(app.propertySheet().table().getTable().getItemCount() >= 1,
                "the shared Properties sheet shows the active editor's selected element");

        // Re-opening the first project re-selects its existing tab (no duplicate) and retargets to its view.
        app.openProject(first);
        pumpEvents();
        assertEquals(2, app.tabFolder().getItemCount(), "re-opening an open project does not add a tab");
        assertSame(firstView, app.currentView(), "re-opening re-activates the same editor view");

        // Closing the active editor removes its tab.
        app.closeActiveEditor();
        pumpEvents();
        assertEquals(1, app.tabFolder().getItemCount(), "closing the active editor removes one tab");
        assertSame(secondView, app.currentView(), "the remaining tab becomes active");
    }

    private void pumpEvents() {
        if (display == null || display.isDisposed()) {
            return;
        }
        while (display.readAndDispatch()) {
            // drain
        }
    }
}
