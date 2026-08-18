package com.vellum.workbench.ui.actions;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.directory.DirNode;
import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.files.Attachment;
import com.humanfactor.emf.repository.clientkit.files.BlobService;
import com.humanfactor.emf.repository.clientkit.files.HttpBlobTransport;
import com.humanfactor.emf.repository.clientkit.files.ProjectSpaceFileNodeStore;
import com.vellum.workbench.ui.ModelExplorerView;
import com.vellum.workbench.ui.providers.StructuredEntry;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.Locale;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Shared plumbing for the M9 attachment actions (drill-down {@code vellum-rcp-file-attachments.md}): builds the
 * per-project {@link BlobService} (a {@link ProjectSpaceFileNodeStore} over the checked-out space and an
 * {@link HttpBlobTransport} over the connected client — the recipe {@code VellumCli} uses at checkout), maps a
 * selected File node back to its {@link Attachment} by element id, and guesses a content type. Kept together so the
 * four handlers stay thin.
 */
final public class BlobActions {

    private BlobActions() {
    }

    /** The per-project blob service for {@code project}, or {@code null} (after a message) if not connected. */
    public static BlobService blobsFor(Shell shell, ProjectSpaceView project) {
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            MessageDialog.openInformation(shell, "Attachments", "Connect to a server first.");
            return null;
        }
        ProjectSpace space = project.open();
        return new BlobService(new ProjectSpaceFileNodeStore(space), new HttpBlobTransport(session.client()));
    }

    /** The {@link Attachment} for a File node, matched by element id within its folder, or {@code null}. */
    public static Attachment attachmentFor(BlobService blobs, DirNode file) {
        return blobs.list(parentFolder(file.path())).stream()
                .filter(candidate -> candidate.id().equals(file.id()))
                .findFirst().orElse(null);
    }

    /** The folder path containing {@code path} — its parent, or the root ({@code ""}). */
    static String parentFolder(String path) {
        int slash = path.lastIndexOf('/');
        return slash <= 0 ? "" : path.substring(0, slash);
    }

    /** The selected element if it is a File node, else {@code null}. */
    public static StructuredEntry selectedFile(ExecutionEvent event) {
        Object first = firstElement(event);
        return first instanceof StructuredEntry entry && entry.node().kind() == NodeKind.FILE ? entry : null;
    }

    /** The project the current selection belongs to (a project node, or a node under one), else {@code null}. */
    public static ProjectSpaceView selectedProject(ExecutionEvent event) {
        Object first = firstElement(event);
        if (first instanceof ProjectSpaceView project) {
            return project;
        }
        return first instanceof StructuredEntry entry ? entry.project() : null;
    }

    public static Object firstElement(ExecutionEvent event) {
        IStructuredSelection selection = HandlerUtil.getCurrentStructuredSelection(event);
        return selection == null || selection.isEmpty() ? null : selection.getFirstElement();
    }

    /** Refreshes the Model Explorer after a mutation, when it is the active part. */
    public static void refreshNavigator(ExecutionEvent event) {
        IWorkbenchPart part = HandlerUtil.getActivePart(event);
        if (part instanceof ModelExplorerView view) {
            view.refresh();
        }
    }

    /** A best-effort content type from the file extension. */
    public static String contentType(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".txt") || lower.endsWith(".md")) {
            return "text/plain";
        }
        if (lower.endsWith(".xml") || lower.endsWith(".xmi") || lower.endsWith(".ecore")) {
            return "application/xml";
        }
        if (lower.endsWith(".json")) {
            return "application/json";
        }
        if (lower.endsWith(".png")) {
            return "image/png";
        }
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (lower.endsWith(".svg")) {
            return "image/svg+xml";
        }
        if (lower.endsWith(".pdf")) {
            return "application/pdf";
        }
        return "application/octet-stream";
    }
}
