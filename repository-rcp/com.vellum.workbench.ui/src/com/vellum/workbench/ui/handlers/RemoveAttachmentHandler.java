package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.clientkit.files.Attachment;
import com.humanfactor.emf.repository.clientkit.files.BlobService;
import com.vellum.workbench.ui.actions.BlobActions;
import com.vellum.workbench.ui.providers.StructuredEntry;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Remove an attachment (M9; drill-down {@code vellum-rcp-file-attachments.md}): deletes the selected File node
 * through {@link BlobService#remove} after confirmation. The bytes stay in the store until a blob GC pass reclaims
 * them; history that still references the hash keeps them reachable.
 */
public final class RemoveAttachmentHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        StructuredEntry file = BlobActions.selectedFile(event);
        if (file == null) {
            MessageDialog.openInformation(shell, "Remove Attachment", "Select an attached file.");
            return null;
        }
        BlobService blobs = BlobActions.blobsFor(shell, file.project());
        if (blobs == null) {
            return null;
        }
        Attachment attachment = BlobActions.attachmentFor(blobs, file.node());
        if (attachment == null) {
            MessageDialog.openError(shell, "Remove Attachment", "This file is not an attachment.");
            return null;
        }
        if (!MessageDialog.openConfirm(shell, "Remove Attachment",
                "Remove " + attachment.name() + " from the project? Commit to make it permanent.")) {
            return null;
        }
        try {
            blobs.remove(attachment);
            BlobActions.refreshNavigator(event);
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Remove failed", String.valueOf(failed.getMessage()));
        }
        return null;
    }
}
