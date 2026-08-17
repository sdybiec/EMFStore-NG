package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.security.SessionId;
import com.vellum.workbench.ui.ModelRepositoriesView;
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
 * Import project history (spec §13.4; drill-down {@code vellum-rcp-model-repositories-vs-emfstore.md} §9.5): reads a
 * {@code .vellumhistory} bundle and re-materializes it on the selected server as a <b>new</b> project (the caller
 * becomes its owner). Runs on the selected server root's session; the server refuses an id that already exists.
 */
public final class ImportHistoryHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        if (!(HandlerUtil.getCurrentSelection(event) instanceof IStructuredSelection selection)
                || !(selection.getFirstElement() instanceof RepositoryServerNode node)
                || node.session() == null) {
            return null;
        }
        Shell shell = HandlerUtil.getActiveShell(event);
        RepositorySession session = node.session();

        FileDialog fileDialog = new FileDialog(shell, SWT.OPEN);
        fileDialog.setText("Import Project History");
        fileDialog.setFilterExtensions(new String[] {"*.vellumhistory", "*.*"});
        String source = fileDialog.open();
        if (source == null) {
            return null;
        }
        InputDialog idDialog = new InputDialog(shell, "Import Project History",
                "New project id on " + node.label() + ":", suggestId(source),
                id -> id == null || id.isBlank() ? "Enter a project id." : null);
        if (idDialog.open() != Window.OK) {
            return null;
        }
        String projectId = idDialog.getValue().trim();
        try {
            byte[] bundle = Files.readAllBytes(Path.of(source));
            SessionId sessionId = session.connection().session().orElseThrow().session();
            session.repositories().importHistory(sessionId, projectId, bundle);
            ModelRepositoriesView.refreshAllAsync();
            MessageDialog.openInformation(shell, "Import Project History",
                    "Imported '" + projectId + "' from\n" + source + ".");
        } catch (Exception failed) {
            MessageDialog.openError(shell, "Import failed",
                    "Could not import '" + projectId + "'.\n\n" + failed.getMessage());
        }
        return null;
    }

    /** A default project id from the bundle file name (its stem). */
    private static String suggestId(String path) {
        String name = Path.of(path).getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
