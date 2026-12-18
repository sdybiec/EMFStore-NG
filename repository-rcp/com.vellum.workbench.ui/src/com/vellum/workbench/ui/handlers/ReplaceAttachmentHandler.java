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
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Replace an attachment's bytes (M9; drill-down {@code vellum-rcp-file-attachments.md}): repoints the selected File
 * node at a newly picked file through {@link BlobService#replace}. It is an ordinary recorded change, staged for the
 * next commit.
 */
public final class ReplaceAttachmentHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        StructuredEntry file = BlobActions.selectedFile(event);
        if (file == null) {
            MessageDialog.openInformation(shell, "Replace Attachment", "Select an attached file.");
            return null;
        }
        BlobService blobs = BlobActions.blobsFor(shell, file.project());
        if (blobs == null) {
            return null;
        }
        Attachment attachment = BlobActions.attachmentFor(blobs, file.node());
        if (attachment == null) {
            MessageDialog.openError(shell, "Replace Attachment", "This file is not an attachment.");
            return null;
        }

        FileDialog picker = new FileDialog(shell, SWT.OPEN);
        picker.setText("Replace " + attachment.name());
        String picked = picker.open();
        if (picked == null) {
            return null;
        }
        try {
            try (java.io.InputStream in = Files.newInputStream(Path.of(picked))) {
                blobs.replace(attachment, in);
            }
            BlobActions.refreshNavigator(event);
            MessageDialog.openInformation(shell, "Replace Attachment",
                    "Replaced " + attachment.name() + " — commit to upload.");
        } catch (IOException | RuntimeException failed) {
            MessageDialog.openError(shell, "Replace failed", String.valueOf(failed.getMessage()));
        }
        return null;
    }
}
