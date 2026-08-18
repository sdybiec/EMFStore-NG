package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.vellum.workbench.ui.actions.BlobActions;
import com.vellum.workbench.ui.providers.StructuredEntry;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Rename: renames the selected structure node (model, folder, or file) in its project through
 * {@code DirectoryFacade.rename}. A pending change — commit to publish it.
 */
public final class RenameHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        if (!(BlobActions.firstElement(event) instanceof StructuredEntry entry)) {
            MessageDialog.openInformation(shell, "Rename", "Select a model or folder to rename.");
            return null;
        }
        ProjectSpaceView project = entry.project();
        String current = entry.node().name();
        InputDialog dialog = new InputDialog(shell, "Rename", "New name:", current,
                name -> name == null || name.isBlank() ? "A name is required" : null);
        if (dialog.open() != Window.OK) {
            return null;
        }
        String newName = dialog.getValue().trim();
        if (newName.equals(current)) {
            return null;
        }
        try {
            project.directory().rename(entry.node().id(), newName);
            BlobActions.refreshNavigator(event);
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Rename",
                    "Could not rename '" + current + "'.\n\n" + failed.getMessage());
        }
        return null;
    }
}
