package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.clientkit.files.Attachment;
import com.humanfactor.emf.repository.clientkit.files.BlobService;
import com.vellum.workbench.ui.actions.BlobActions;
import com.vellum.workbench.ui.providers.StructuredEntry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.program.Program;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Open an attachment (M9; drill-down {@code vellum-rcp-file-attachments.md}): downloads the selected File node's
 * bytes through {@link BlobService#open} (a lazy fetch — cached after the first read), writes them to a temp file,
 * and hands it to the OS default application. A blob that has not been uploaded yet is reported rather than opened.
 */
public final class OpenAttachmentHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        StructuredEntry file = BlobActions.selectedFile(event);
        if (file == null) {
            MessageDialog.openInformation(shell, "Open Attachment", "Select an attached file.");
            return null;
        }
        BlobService blobs = BlobActions.blobsFor(shell, file.project());
        if (blobs == null) {
            return null;
        }
        try {
            Attachment attachment = BlobActions.attachmentFor(blobs, file.node());
            if (attachment == null) {
                MessageDialog.openError(shell, "Open Attachment", "This file is not an attachment.");
                return null;
            }
            byte[] bytes = blobs.open(attachment); // throws if the blob is not available (not uploaded / offline)
            Path temp = Files.createTempFile("vellum-", "-" + attachment.name());
            Files.write(temp, bytes);
            Program.launch(temp.toString());
        } catch (IOException | RuntimeException failed) {
            MessageDialog.openError(shell, "Open Attachment",
                    "Could not open the attachment.\n\n" + failed.getMessage());
        }
        return null;
    }
}
