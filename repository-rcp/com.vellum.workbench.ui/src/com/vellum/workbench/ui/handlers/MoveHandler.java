package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.client.workspace.directory.SearchQuery;
import com.humanfactor.emf.repository.client.workspace.directory.SearchResult;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.vellum.workbench.ui.actions.BlobActions;
import com.vellum.workbench.ui.providers.StructuredEntry;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.dialogs.ElementListSelectionDialog;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Move: relocates the selected structure node (model or folder) into another folder through
 * {@code DirectoryFacade.move}. The destination is chosen from the project's folders (plus the project root). A
 * pending change — commit to publish it.
 */
public final class MoveHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        if (!(BlobActions.firstElement(event) instanceof StructuredEntry entry)) {
            MessageDialog.openInformation(shell, "Move", "Select a model or folder to move.");
            return null;
        }
        ProjectSpaceView project = entry.project();

        List<String> destinations = new ArrayList<>();
        destinations.add(""); // the project root
        for (SearchResult folder : project.directory().search(new SearchQuery(null, null, NodeKind.FOLDER, null))) {
            if (!folder.id().equals(entry.node().id())) { // never offer the node itself as its own destination
                destinations.add(folder.path());
            }
        }

        ElementListSelectionDialog dialog = new ElementListSelectionDialog(shell, folderLabels());
        dialog.setTitle("Move");
        dialog.setMessage("Move '" + entry.node().name() + "' to folder:");
        dialog.setElements(destinations.toArray());
        if (dialog.open() != Window.OK || dialog.getFirstResult() == null) {
            return null;
        }
        String destination = (String) dialog.getFirstResult();
        try {
            project.directory().move(entry.node().id(), destination);
            BlobActions.refreshNavigator(event);
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Move",
                    "Could not move '" + entry.node().name() + "'.\n\n" + failed.getMessage());
        }
        return null;
    }

    /** Renders the empty root path as a friendly label. */
    private static LabelProvider folderLabels() {
        return new LabelProvider() {
            @Override
            public String getText(Object element) {
                String path = (String) element;
                return path.isEmpty() ? "/ (project root)" : path;
            }
        };
    }
}
