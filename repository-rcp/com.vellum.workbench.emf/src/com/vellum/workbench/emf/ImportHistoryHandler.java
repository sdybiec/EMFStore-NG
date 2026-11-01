package com.vellum.workbench.emf;

import com.vellum.workbench.ui.ModelRepositoriesView;
import com.vellum.workbench.ui.actions.BackgroundWork;
import com.vellum.workbench.ui.session.RepositoryServerNode;
import com.vellum.workbench.ui.session.RepositorySession;
import java.nio.file.Files;
import java.nio.file.Path;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Import project history (B(iii); drill-down {@code vellum-rcp-model-repositories-vs-emfstore.md} §9.7): reads a
 * {@code .vellumhistory} file and re-materializes it on the selected server as a new project. When the file is a
 * self-contained {@link PortableHistoryBundle}, the bundled metamodel is <b>registered</b> into the workbench first
 * (and persisted), so the imported project is openable even if this workbench did not previously have its metamodel.
 * A plain (metamodel-less) bundle imports unchanged.
 *
 * <p>Optional {@value #PARAM_PATH} and {@value #PARAM_PROJECT_ID} command parameters supply the source file and new
 * project id directly (for scripted/command-service invocations); when absent, the Open and id dialogs prompt as usual.
 */
public final class ImportHistoryHandler extends AbstractHandler {

    /** Optional command parameter: the file to read, bypassing the Open dialog. */
    public static final String PARAM_PATH = "com.vellum.workbench.ui.importHistory.path";
    /** Optional command parameter: the new project id, bypassing the id prompt. */
    public static final String PARAM_PROJECT_ID = "com.vellum.workbench.ui.importHistory.projectId";

    @Override
    public Object execute(ExecutionEvent event) {
        if (!(HandlerUtil.getCurrentSelection(event) instanceof IStructuredSelection selection)
                || !(selection.getFirstElement() instanceof RepositoryServerNode node)
                || node.session() == null) {
            return null;
        }
        Shell shell = HandlerUtil.getActiveShell(event);
        RepositorySession session = node.session();

        String source = event.getParameter(PARAM_PATH);
        boolean interactive = source == null; // a scripted invocation supplies path + id and skips prompts/notifications
        if (interactive) {
            FileDialog fileDialog = new FileDialog(shell, SWT.OPEN);
            fileDialog.setText("Import Project History");
            fileDialog.setFilterExtensions(new String[] {"*.vellumhistory", "*.*"});
            source = fileDialog.open();
        }
        if (source == null) {
            return null;
        }
        String projectId = event.getParameter(PARAM_PROJECT_ID);
        if (projectId == null) {
            InputDialog idDialog = new InputDialog(shell, "Import Project History",
                    "New project id on " + node.label() + ":", suggestId(source),
                    id -> id == null || id.isBlank() ? "Enter a project id." : null);
            if (idDialog.open() != Window.OK) {
                return null;
            }
            projectId = idDialog.getValue().trim();
        }
        try {
            byte[] fileBytes = Files.readAllBytes(Path.of(source));
            // Register a bundled metamodel (if any) and import the history onto the selected server.
            // Off the display thread when a user is watching, for the reason the export carries; the
            // scripted path stays inline because `interactive == false` promises no dialogs.
            String newProjectId = projectId;
            HistoryPortability.Imported imported = interactive
                    ? BackgroundWork.run(shell, "Importing " + projectId + " onto " + node.label() + "…",
                            () -> HistoryPortability.importBytes(session, newProjectId, fileBytes))
                    : HistoryPortability.importBytes(session, projectId, fileBytes);
            ModelRepositoriesView.refreshAllAsync();

            if (interactive) {
                String metamodelNote = imported.registeredMetamodels().isEmpty()
                        ? "" : "\n\nRegistered its metamodel: " + imported.registeredMetamodels() + ".";
                MessageDialog.openInformation(shell, "Import Project History",
                        "Imported '" + projectId + "' from\n" + source + "." + metamodelNote);
            }
        } catch (Exception failed) {
            if (interactive) {
                MessageDialog.openError(shell, "Import failed",
                        "Could not import '" + projectId + "'.\n\n" + failed.getMessage());
            } else {
                throw new RuntimeException("could not import '" + projectId + "'", failed);
            }
        }
        return null;
    }

    private static String suggestId(String path) {
        String name = Path.of(path).getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
