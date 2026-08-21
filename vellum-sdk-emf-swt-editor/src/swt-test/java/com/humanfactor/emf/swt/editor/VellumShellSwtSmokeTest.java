package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;

import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.emf.ecore.EPackage;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Live SWT smoke test for the sample {@link VellumShell} — compiled and run only under the {@code swt} profile, and
 * only with a display (headless CI wraps it in {@code xvfb-run}). It builds the shell's three panes on a {@link Shell},
 * seeds a demo LOCAL project through the real {@link WorkspaceView}, then opens it and proves the navigator lists it and
 * the editor area materialises the model — i.e. the whole host-a-Vellum-editor path runs, not just compiles.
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
    void navigatorListsSeededProjectAndOpeningItMaterialisesTheModel() {
        ProjectSpaceView seeded = VellumShell.seedDemoProject(session.workspace(), metamodel);
        assertNotNull(seeded, "seeding returns the created LOCAL project view");

        VellumShell app = new VellumShell(session, metamodel);
        app.createContents(shell);
        shell.open();
        pumpEvents();

        // Navigator lists the one seeded project.
        Table navTable = (Table) app.navigator().getControl();
        assertEquals(1, navTable.getItemCount(), "the navigator should list the seeded LOCAL project");
        assertTrue(navTable.getItem(0).getText().contains("British Library"),
                "the navigator row shows the project's local name");

        // Nothing is open yet.
        assertTrue(app.currentView() == null, "no editor is open before a project is selected");

        // Open it — the editor area materialises the model tree (Library root).
        app.openProject(seeded);
        pumpEvents();

        assertNotNull(app.currentView(), "opening a project creates the hosted editor view");
        Tree editorTree = (Tree) app.currentView().viewer().getControl();
        assertEquals(1, editorTree.getItemCount(), "the Library root should render in the hosted editor");
        assertEquals(1, app.editorArea().getChildren().length, "the editor area hosts exactly the one editor tree");

        // Re-opening the same project is a no-op (single-editor shell), not a second editor.
        VellumModelEditorView first = app.currentView();
        app.openProject(seeded);
        pumpEvents();
        assertTrue(app.currentView() == first, "re-opening the active project keeps the same editor");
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
