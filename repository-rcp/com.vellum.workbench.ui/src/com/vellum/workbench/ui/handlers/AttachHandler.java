package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.files.BlobService;
import com.vellum.workbench.ui.actions.BlobActions;
import com.vellum.workbench.ui.providers.StructuredEntry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Attach a file (M9; drill-down {@code vellum-rcp-file-attachments.md}): picks a file from disk and adds it as a
 * {@code File} node under the selected folder (or the project root) through {@link BlobService#attach}. The bytes
 * are staged locally and uploaded at the next commit — no eager transfer.
 */
public final class AttachHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        Object first = BlobActions.firstElement(event);

        ProjectSpaceView project;
        String folder;
        if (first instanceof ProjectSpaceView node) {
            project = node;
            folder = "";
        } else if (first instanceof StructuredEntry entry && entry.node().kind() == NodeKind.FOLDER) {
            project = entry.project();
            folder = entry.node().path();
        } else {
            MessageDialog.openInformation(shell, "Attach", "Select a project or folder to attach into.");
            return null;
        }

        FileDialog picker = new FileDialog(shell, SWT.OPEN);
        picker.setText("Attach File");
        String picked = picker.open();
        if (picked == null) {
            return null;
        }

        try {
            Path source = Path.of(picked);
            String name = source.getFileName().toString();
            BlobService blobs = BlobActions.blobsFor(shell, project);
            if (blobs == null) {
                return null;
            }
            // Streamed: with an attachment folder, the file goes straight to disk and is never held whole.
            try (java.io.InputStream in = Files.newInputStream(source)) {
                blobs.attach(folder, name, in, BlobActions.contentType(name));
            }
            BlobActions.refreshNavigator(event);
            MessageDialog.openInformation(shell, "Attach", "Attached " + name + " — commit to upload.");
        } catch (IOException | RuntimeException failed) {
            MessageDialog.openError(shell, "Attach failed", String.valueOf(failed.getMessage()));
        }
        return null;
    }
}
