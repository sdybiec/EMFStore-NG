package com.vellum.workbench.tests;

import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.vellum.workbench.emf.ModelEditorOpener;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.core.commands.Command;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.swtbot.eclipse.finder.widgets.SWTBotView;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotToolbarToggleButton;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.commands.ICommandService;
import org.junit.Assume;
import org.junit.Test;

/**
 * <b>A generated EMF editor on a Vellum model gets the treatment the workbench's own editors get</b>, in two places
 * it did not:
 * <ul>
 *   <li><b>Save As is off.</b> A generated editor allows it unless it is Vellum-aware, and its {@code doSaveAs}
 *       would re-point the project's live model at a file. Measured before the fix: with such an editor active, the
 *       command was defined, handled and enabled, and reachable through Quick Access although no menu offers it. The
 *       Extended Library's editor now refuses it itself, so the workbench's handler is checked by its own
 *       {@code activeWhen}, for the editors that do not.</li>
 *   <li><b>Link with Editor follows it.</b> The Model Explorer followed only editors that say which project they edit;
 *       a generated editor's project is in its {@code vellum:} URI.</li>
 * </ul>
 */
public class AGeneratedEditorIsTreatedAsAVellumEditorTest extends WorkbenchBotTest {

    private static final String MODEL_EXPLORER_ID = "com.vellum.workbench.ui.modelExplorer";
    private static final String LINK_TOOLTIP = "Select the active editor's project in the tree";

    @Test
    public void saveAsIsOffForAGeneratedEditorOnAVellumModel() {
        String projectId = provision("save-as-off");
        AtomicReference<IEditorPart> editor = open(projectId);
        try {
            bot.waitUntil(new DefaultCondition() {
                @Override
                public boolean test() {
                    return !saveAs().isEnabled();
                }

                @Override
                public String getFailureMessage() {
                    return "Save As is still enabled for a generated editor on a vellum: model";
                }
            });
            // The Extended Library's editor now refuses Save As itself (it keeps the Vellum editor contract), so the
            // command being off no longer shows the workbench's handler is. That handler is for generated editors
            // that do not yet: so evaluate its own activeWhen, as plugin.xml declares it, against the workbench's
            // state with this editor active.
            assertTrue("the workbench's Save As handler is not active for a generated editor on a vellum: model",
                    onUiThread((org.eclipse.swtbot.swt.finder.results.BoolResult) () -> saveAsHandlerIsActive()));
        } finally {
            close(editor);
        }
    }

    @Test
    public void linkWithEditorFollowsAGeneratedEditor() {
        String projectId = provision("link-generated");
        SWTBotView explorer = bot.viewById(MODEL_EXPLORER_ID);
        explorer.show();
        SWTBotToolbarToggleButton link = explorer.toolbarToggleButton(LINK_TOOLTIP);
        boolean wasOn = link.isChecked();
        if (!wasOn) {
            link.click();
        }
        AtomicReference<IEditorPart> editor = open(projectId);
        try {
            bot.waitUntil(new DefaultCondition() {
                @Override
                public boolean test() {
                    return projectId.equals(selectedProject());
                }

                @Override
                public String getFailureMessage() {
                    return "Link with Editor did not select " + projectId + "; the Model Explorer selected "
                            + selectedProject();
                }
            });
        } finally {
            close(editor);
            if (!wasOn) {
                explorer.show();
                link.click();
            }
        }
    }

    private static String provision(String name) {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());
        String projectId = name + "-" + System.nanoTime();
        GeneratedEditorOpenTest.provisionLocalModel(workspace, projectId);
        return projectId;
    }

    private static AtomicReference<IEditorPart> open(String projectId) {
        AtomicReference<IEditorPart> editor = new AtomicReference<>();
        onUiThread((org.eclipse.swtbot.swt.finder.results.VoidResult) () -> {
            try {
                IEditorPart opened = new ModelEditorOpener().open(PlatformUI.getWorkbench().getActiveWorkbenchWindow()
                        .getActivePage(), projectId, "Extended Library", EXTLibraryPackage.eNS_URI, null);
                opened.getSite().getPage().activate(opened);
                editor.set(opened);
            } catch (Exception opening) {
                throw new IllegalStateException(opening);
            }
        });
        return editor;
    }

    private static void close(AtomicReference<IEditorPart> editor) {
        onUiThread((org.eclipse.swtbot.swt.finder.results.VoidResult) () ->
                editor.get().getSite().getPage().closeEditor(editor.get(), false));
    }

    /** Whether NoSaveAsForVellumModels' declared activeWhen holds in the workbench's current state. */
    private static boolean saveAsHandlerIsActive() {
        org.eclipse.core.runtime.IConfigurationElement handler = java.util.Arrays.stream(
                org.eclipse.core.runtime.Platform.getExtensionRegistry()
                        .getConfigurationElementsFor("org.eclipse.ui.handlers"))
                .filter(element -> "org.eclipse.ui.file.saveAs".equals(element.getAttribute("commandId"))
                        && "com.vellum.workbench.emf.NoSaveAsForVellumModels".equals(element.getAttribute("class")))
                .findFirst().orElseThrow(() -> new AssertionError("no Save As handler for Vellum models is declared"));
        try {
            org.eclipse.core.expressions.Expression activeWhen = org.eclipse.core.expressions.ExpressionConverter
                    .getDefault().perform(handler.getChildren("activeWhen")[0].getChildren()[0]);
            return activeWhen.evaluate(PlatformUI.getWorkbench().getService(
                    org.eclipse.ui.handlers.IHandlerService.class).getCurrentState())
                    == org.eclipse.core.expressions.EvaluationResult.TRUE;
        } catch (org.eclipse.core.runtime.CoreException unreadable) {
            throw new AssertionError("the handler's activeWhen cannot be read", unreadable);
        }
    }

    private static Command saveAs() {
        return onUiThread((org.eclipse.swtbot.swt.finder.results.Result<Command>) () ->
                PlatformUI.getWorkbench().getService(ICommandService.class).getCommand("org.eclipse.ui.file.saveAs"));
    }

    private static String selectedProject() {
        return onUiThread((org.eclipse.swtbot.swt.finder.results.Result<String>) () -> {
            IViewPart explorer = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage()
                    .findView(MODEL_EXPLORER_ID);
            Object selected = ((IStructuredSelection) explorer.getSite().getSelectionProvider().getSelection())
                    .getFirstElement();
            return selected instanceof ProjectSpaceView project ? project.projectId() : String.valueOf(selected);
        });
    }
}
