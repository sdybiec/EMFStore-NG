package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.clientkit.files.Attachment;
import com.humanfactor.emf.repository.clientkit.files.BlobService;
import com.vellum.rcp.ui.BackgroundWork;
import com.vellum.workbench.ui.actions.BlobActions;
import com.vellum.workbench.ui.providers.StructuredEntry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Open an attachment (M9; drill-down {@code vellum-rcp-file-attachments.md}): downloads the selected File node's
 * bytes through {@link BlobService#open} (a lazy fetch — cached after the first read, so a miss is a round
 * trip and runs off the display thread), writes them to a temp file,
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
            // Off the display thread, because this is a network fetch on a cache miss: BlobService.open reads
            // the local cache and falls through to BlobTransport.getBlob, so opening an attachment nobody on
            // this client has read yet blocked the event loop for a round trip. It was the only unwrapped
            // server call left among the blob handlers — the uploads already go through here from
            // SyncHandler and CommitHandler, and attach/replace do no network at all, since BlobService
            // records bytes locally and uploadPending is what pushes them.
            //
            // `run` and not `reporting`: a download has no denominator to report. BlobTransport is byte[] in,
            // byte[] out, so the honest rendering is the indeterminate task `run` already opens — and
            // `reporting`'s own note names the upload as the producer that does know a total. Nor
            // `abandonable`: there is no declared safe point inside one transport call, and a dialog offering a
            // stop that only stops listening is the button this design refuses to draw.
            Path temp = Files.createTempFile("vellum-", "-" + attachment.name());
            // Streamed into the temp file: the content is never held whole in memory.
            BackgroundWork.run(shell, "Downloading " + attachment.name() + "…", () -> {
                try (java.io.InputStream in = blobs.openStream(attachment)) { // throws if unavailable
                    Files.copy(in, temp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
                return temp;
            });
            BlobActions.openInDefaultApp(temp);
        } catch (IOException | RuntimeException failed) {
            MessageDialog.openError(shell, "Open Attachment",
                    "Could not open the attachment.\n\n" + failed.getMessage());
        }
        return null;
    }
}
