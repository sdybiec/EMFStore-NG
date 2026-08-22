package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.client.workspace.directory.FolderDeletePolicy;
import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.vellum.workbench.ui.actions.BlobActions;
import com.vellum.workbench.ui.providers.StructuredEntry;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Delete Folder: removes the selected {@code Folder} node from its project's reserved structure (spec §6) through
 * {@code DirectoryFacade.delete}. An empty folder deletes with {@link FolderDeletePolicy#REQUIRE_EMPTY}; a non-empty
 * one prompts and, on confirmation, deletes recursively ({@link FolderDeletePolicy#CASCADE}) — every model, file and
 * subfolder beneath it. Recorded as a pending change; a Commit applies it on the server. {@code Model} nodes are
 * handled by Delete Model instead — the handler gates to folders.
 */
public final class DeleteFolderHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        Object first = firstElement(event);
        if (!(first instanceof StructuredEntry entry) || entry.node().kind() != NodeKind.FOLDER) {
            MessageDialog.openInformation(shell, "Delete Folder", "Select a folder to delete.");
            return null;
        }
        ProjectSpaceView project = entry.project();
        String folderName = entry.node().name();
        boolean empty = project.list(entry.node().path()).isEmpty();

        String prompt = empty
                ? "Delete the folder '" + folderName + "'?"
                : "The folder '" + folderName + "' is not empty. Delete it and everything inside it?";
        boolean confirmed = MessageDialog.openConfirm(shell, "Delete Folder",
                prompt + "\n\nThis is recorded as a pending change; commit " + project.projectId()
                        + " to apply it on the server.");
        if (!confirmed) {
            return null;
        }

        try {
            project.directory().delete(entry.node().id(),
                    empty ? FolderDeletePolicy.REQUIRE_EMPTY : FolderDeletePolicy.CASCADE);
            BlobActions.refreshNavigator(event); // structural edit fires no workspace event — refresh the tree
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Delete Folder",
                    "Could not delete '" + folderName + "'.\n\n" + failed.getMessage());
        }
        return null;
    }

    private static Object firstElement(ExecutionEvent event) {
        if (HandlerUtil.getCurrentSelection(event) instanceof IStructuredSelection selection && !selection.isEmpty()) {
            return selection.getFirstElement();
        }
        return null;
    }
}
