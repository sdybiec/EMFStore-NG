package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;

import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.NestingAwareCommandStack;
import com.vellum.workbench.emf.ModelEditorOpener;
import com.vellum.workbench.emf.ReflectiveModelEditorInput;
import com.vellum.workbench.ui.session.WorkbenchSession;

import org.eclipse.emf.edit.domain.IEditingDomainProvider;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.junit.Assume;
import org.junit.Test;

/**
 * The reflective editor edits on a stack that can announce command boundaries.
 *
 * <h2>Why one constructor argument deserves a UI test</h2>
 * {@code ReflectiveModelEditor.wireLiveResource} builds its editing domain on a {@link NestingAwareCommandStack}
 * rather than a plain {@code BasicCommandStack}. Revert that one argument and the editor still compiles, still
 * opens, still records every edit, and still passes every other test in this bundle — while silently losing the two
 * guarantees only the stack can provide: a nested {@code execute} stops announcing a boundary in the middle of the
 * user's action, and an edit made outside any command is absorbed by the next one and then labelled with that
 * command's name.
 *
 * <p>Both of those are unit-tested against the recorder, and neither test would notice, because they construct the
 * stack themselves. The recorder's guarantees are only ever as good as the stack the editor actually hands it, and
 * this is the only place that says which one that is.
 *
 * <p>Skipped rather than failed when the workspace is not loaded, like its neighbours; needs a display, so run the
 * Tycho build under {@code xvfb-run}.
 */
public class ReflectiveEditorCommandStackTest extends WorkbenchBotTest {

    @Test
    public void theReflectiveEditorEditsOnAStackThatAnnouncesCommandBoundaries() {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        String projectId = GeneratedEditorOpenTest.uniqueProjectId(workspace, "reflective-stack-uitest");
        GeneratedEditorOpenTest.provisionLocalModel(workspace, projectId);

        // The assertion runs HERE, on the JUnit thread, and not inside syncExec. An assertion that fails inside
        // syncExec does not fail the test: SWT hands the exception to the display's runtime-exception handler,
        // which logs it. Verified rather than assumed — assertTrue(msg, false) placed inside a syncExec in this
        // very class ran and the test still reported green. So the UI thread computes a fact and returns it, and
        // the checking happens where a failure can be seen.
        String stackType = UIThreadRunnable.syncExec((Result<String>) () -> {
            IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
            IEditorPart editor;
            try {
                editor = new ModelEditorOpener().openReflective(page,
                        new ReflectiveModelEditorInput(projectId, "Extended Library", EXTLibraryPackage.eNS_URI));
            } catch (Exception opening) {
                return "could not open the reflective editor: " + opening;
            }
            try {
                if (!(editor instanceof IEditingDomainProvider provider)) {
                    return "the editor provides no editing domain: " + editor.getClass().getName();
                }
                return provider.getEditingDomain().getCommandStack().getClass().getName();
            } finally {
                page.closeEditor(editor, false);
            }
        });

        assertEquals("the reflective editor's command stack must be one that announces command boundaries; a plain "
                        + "BasicCommandStack compiles, opens and records, and gives up nesting suppression and the "
                        + "start signal without a word",
                NestingAwareCommandStack.class.getName(), stackType);
    }
}
