package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.vellum.workbench.ui.actions.BlobActions;
import com.vellum.workbench.ui.providers.StructuredEntry;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * New Folder: creates a folder in the selected project's reserved structure (spec §6) through
 * {@code DirectoryFacade.createFolder}, under the selected folder (or the project root). A pending change — commit to
 * publish it.
 */
public final class NewFolderHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        ProjectSpaceView project = BlobActions.selectedProject(event);
        if (project == null) {
            MessageDialog.openInformation(shell, "New Folder", "Select a project or folder.");
            return null;
        }
        String parentPath = selectedFolderPath(event);
        InputDialog dialog = new InputDialog(shell, "New Folder", "Folder name:", "",
                name -> name == null || name.isBlank() ? "A folder name is required" : null);
        if (dialog.open() != Window.OK) {
            return null;
        }
        try {
            project.directory().createFolder(parentPath, dialog.getValue().trim());
            BlobActions.refreshNavigator(event);
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "New Folder", "Could not create the folder.\n\n" + failed.getMessage());
        }
        return null;
    }

    /** The path to create under: a selected folder's path, else the project root (""). */
    private static String selectedFolderPath(ExecutionEvent event) {
        if (HandlerUtil.getCurrentSelection(event) instanceof IStructuredSelection selection
                && selection.getFirstElement() instanceof StructuredEntry entry
                && entry.node().kind() == NodeKind.FOLDER) {
            return entry.node().path();
        }
        return "";
    }
}
