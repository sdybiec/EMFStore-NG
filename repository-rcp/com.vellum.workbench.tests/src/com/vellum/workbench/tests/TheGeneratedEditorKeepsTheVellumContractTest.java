package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;

import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.vellum.workbench.emf.VellumModelUri;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.emf.common.ui.URIEditorInput;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.junit.Assume;
import org.junit.Test;

/**
 * <b>The Extended Library's generated editor keeps the Vellum editor contract</b> ({@link VellumEditorContract}), on
 * its own: opened directly on its {@code vellum:} input, without {@code ModelEditorOpener}'s help.
 *
 * <p>This is the editor the Vellum-aware JET templates are meant to generate
 * ({@code vellum-aware-generated-editor.md}), so the contract is what the templates' output is held to.
 */
public class TheGeneratedEditorKeepsTheVellumContractTest extends WorkbenchBotTest {

    private static final String EXTLIBRARY_EDITOR_ID =
            "org.eclipse.emf.examples.extlibrary.presentation.EXTLibraryEditorID";

    @Test
    public void theExtendedLibraryEditorKeepsEveryItem() {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());
        String projectId = "vellum-editor-contract-" + System.nanoTime();
        GeneratedEditorOpenTest.provisionLocalModel(workspace, projectId);

        AtomicReference<IEditorPart> editor = new AtomicReference<>();
        List<String> broken;
        try {
            String opened = onUiThread((org.eclipse.swtbot.swt.finder.results.Result<String>) () -> {
                IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
                try {
                    editor.set(page.openEditor(new URIEditorInput(VellumModelUri.of(projectId, "Extended Library",
                            EXTLibraryPackage.eNS_URI), "Extended Library"), EXTLIBRARY_EDITOR_ID));
                } catch (Exception failed) {
                    return "could not open the editor: " + failed;
                }
                // A generated editor names its current viewer when its tree takes focus, and a widget takes focus
                // only in the active shell. An earlier test can leave the workbench window inactive, so make it
                // active, as it is when a user opens an editor, and let the focus events arrive before asking.
                page.getWorkbenchWindow().getShell().forceActive();
                page.activate(editor.get());
                editor.get().setFocus();
                return null;
            });
            broken = opened != null ? List.of(opened)
                    : onUiThread((org.eclipse.swtbot.swt.finder.results.Result<List<String>>) () -> {
                        while (PlatformUI.getWorkbench().getDisplay().readAndDispatch()) {
                            // let the focus events and the editor's own asyncExec page activation run
                        }
                        return VellumEditorContract.violations(editor.get());
                    });
        } finally {
            onUiThread((org.eclipse.swtbot.swt.finder.results.VoidResult) () -> {
                if (editor.get() != null) {
                    editor.get().getSite().getPage().closeEditor(editor.get(), false);
                }
            });
        }
        assertEquals("the generated editor breaks the Vellum editor contract", List.of(), broken);
    }
}
