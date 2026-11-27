package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.vellum.workbench.emf.ModelEditorOpener;
import com.vellum.workbench.emf.ReflectiveModelEditor;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.core.runtime.Platform;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPartReference;
import org.eclipse.ui.PlatformUI;
import org.junit.Assume;
import org.junit.Test;

/**
 * An editor that cannot record a live model opens the reflective editor in its place, says why, and is not tried
 * again this session ({@code ModelEditorOpener.openIn}).
 *
 * <p>The open used to fail there: the editor was closed and its refusal shown as an error, so a model whose only
 * registered editor was a stock EMF editor, built on a plain {@code BasicCommandStack}, could not be opened at all,
 * though the reflective editor records it correctly. Refusing the editor stays, and {@code
 * UnsupportedStackIsRefusedTest} holds that half; what changed is that the refusal no longer refuses the model.
 *
 * <p>The editor is {@code StockStackEditor}, declared in this bundle with no binding, so the test names it rather
 * than routing a model to it. Runs in both modes of the workbench suite: with live models on, the refused editor has
 * borrowed the space's live model, which the reflective editor can take only once it is back.
 *
 * <p>Results are collected on the UI thread and asserted after it, because an assertion that fails inside a
 * {@code syncExec} does not fail the test ({@code GeneratedEditorOpenTest}).
 */
public class ARefusedEditorOpensTheReflectiveEditorTest extends WorkbenchBotTest {

    private static final String STOCK_EDITOR = "com.vellum.workbench.tests.stockStackEditor";
    private static final String MODEL = "Extended Library";

    @Test
    public void theReflectiveEditorOpensInsteadRecordsTheEditAndTheRefusedEditorIsNotTriedAgain() throws Exception {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());
        String projectId = GeneratedEditorOpenTest.uniqueProjectId(workspace, "refused-editor-uitest");
        GeneratedEditorOpenTest.provisionLocalModel(workspace, projectId);

        List<String> opened = new ArrayList<>();
        List<String> stillOpen = new ArrayList<>();
        AtomicInteger stockOpens = new AtomicInteger();
        int[] recorded = new int[1];
        onUiThread((VoidResult) () -> {
            IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
            IPartListener2 counting = new IPartListener2() {
                @Override
                public void partOpened(IWorkbenchPartReference reference) {
                    if (STOCK_EDITOR.equals(reference.getId())) {
                        stockOpens.incrementAndGet();
                    }
                }
            };
            page.addPartListener(counting);
            try {
                ModelEditorOpener opener = new ModelEditorOpener();
                IEditorPart first = opener.openIn(page, STOCK_EDITOR, projectId, MODEL, EXTLibraryPackage.eNS_URI,
                        null);
                opened.add(first.getClass().getName());
                for (IEditorReference reference : page.getEditorReferences()) {
                    if (STOCK_EDITOR.equals(reference.getId())) {
                        stillOpen.add(reference.getId());
                    }
                }
                recorded[0] = editRecords(workspace, projectId, first);
                page.closeEditor(first, false);

                IEditorPart second = opener.openIn(page, STOCK_EDITOR, projectId, MODEL, EXTLibraryPackage.eNS_URI,
                        null);
                opened.add(second.getClass().getName());
                page.closeEditor(second, false);
            } catch (Exception opening) {
                opened.add("threw: " + opening);
            } finally {
                page.removePartListener(counting);
            }
        });

        String reflective = ReflectiveModelEditor.class.getName();
        assertEquals("both opens land in the reflective editor", List.of(reflective, reflective), opened);
        assertEquals("the refused editor is closed, not left holding the model", List.of(), stillOpen);
        assertTrue("an edit in the reflective editor that took the model's place is recorded: " + recorded[0],
                recorded[0] > 0);
        assertEquals("the refused editor is opened once, the first time, and never again this session",
                1, stockOpens.get());
        assertTrue("the refusal is in the Error Log, naming the editor and the remedy",
                logged(STOCK_EDITOR + " cannot record a live model"));
    }

    /** Sets the library's name through the editor's command stack; the pending operations it added. */
    private static int editRecords(WorkspaceView workspace, String projectId, IEditorPart editor) {
        EditingDomain domain = ((ReflectiveModelEditor) editor).getEditingDomain();
        Library library = null;
        for (Resource resource : domain.getResourceSet().getResources()) {
            EList<EObject> contents = resource.getContents();
            if (!contents.isEmpty() && contents.get(0) instanceof Library found) {
                library = found;
            }
        }
        if (library == null) {
            return -1;
        }
        ProjectSpace space = workspace.project(projectId).orElseThrow().open();
        int before = space.pendingOperations().size();
        domain.getCommandStack().execute(SetCommand.create(domain, library,
                EXTLibraryPackage.Literals.LIBRARY__NAME, "edited in the reflective editor"));
        return space.pendingOperations().size() - before;
    }

    private static boolean logged(String text) throws Exception {
        Path log = Path.of(Platform.getLogFileLocation().toOSString());
        long deadline = System.nanoTime() + 10_000_000_000L; // the log is written off the caller's thread
        while (System.nanoTime() < deadline) {
            if (Files.exists(log) && Files.readString(log, StandardCharsets.UTF_8).contains(text)) {
                return true;
            }
            Thread.sleep(50);
        }
        return false;
    }
}
