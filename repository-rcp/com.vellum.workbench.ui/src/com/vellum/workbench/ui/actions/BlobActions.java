package com.vellum.workbench.ui.actions;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.directory.DirNode;
import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.files.Attachment;
import com.humanfactor.emf.repository.clientkit.files.BlobService;
import com.humanfactor.emf.repository.clientkit.files.HttpBlobTransport;
import com.humanfactor.emf.repository.clientkit.files.LocalBlobFolder;
import com.humanfactor.emf.repository.clientkit.files.ProjectSpaceFileNodeStore;
import com.vellum.workbench.ui.ModelExplorerView;
import com.vellum.workbench.ui.providers.StructuredEntry;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.swt.program.Program;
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

    /**
     * The terminal "hand a downloaded attachment to the OS" step, as a swappable seam. Production launches the OS
     * default application ({@link Program#launch}); a UI test replaces it to capture the opened temp file instead of
     * spawning an external program — which is meaningless, and unassertable, on a headless CI display. Lives here (a
     * public, exported class) rather than on the handler so the test bundle can install a capturing opener; restore
     * the default after. Not for production reassignment.
     */
    public static Consumer<Path> opener = file -> Program.launch(file.toString());

    /** Hands {@code file} to the OS default application through the current {@link #opener}. */
    public static void openInDefaultApp(Path file) {
        opener.accept(file);
    }

    /**
     * The per-project blob service for {@code project}, or {@code null} (after a message) if not connected.
     *
     * <p><b>Cached per open project space, within a session.</b> {@link BlobService} owns the local blob cache that
     * makes an attach openable <em>before</em> it is uploaded (the bytes are cached at attach; upload happens at
     * commit). Building a fresh service on every Attach/Open/Replace/Remove threw that cache away, so opening a
     * just-attached file fell through to a server fetch of a blob not yet on the server — and failed. Reusing one
     * service per space keeps the cache alive across those actions, so Open works immediately (and offline) after
     * Attach. The cache is dropped when the session changes (a new connection ⇒ a new client), and a re-opened
     * project yields a new {@link ProjectSpace} and thus a new service.
     */
    public static synchronized BlobService blobsFor(Shell shell, ProjectSpaceView project) {
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            MessageDialog.openInformation(shell, "Attachments", "Connect to a server first.");
            return null;
        }
        return serviceFor(session, project, project.open());
    }

    /**
     * The blob service for {@code project}'s open {@code space} in {@code session}: the one {@link #blobsFor} gives
     * Attach and Open, so Commit and Sync upload what they attached. Over the project's attachment folder when it
     * has one ({@link ProjectSpaceView#attachmentFolder()}), so its content is streamed, never held whole in memory,
     * and what is attached but not yet uploaded survives a restart; in memory otherwise.
     */
    public static synchronized BlobService serviceFor(RepositorySession session, ProjectSpaceView project,
            ProjectSpace space) {
        if (session != boundSession) {
            services.clear();
            boundSession = session;
        }
        return services.computeIfAbsent(space, s -> {
            ProjectSpaceFileNodeStore nodes = new ProjectSpaceFileNodeStore(s);
            HttpBlobTransport transport = new HttpBlobTransport(session.client());
            return project.attachmentFolder()
                    .map(folder -> new BlobService(nodes, transport, new LocalBlobFolder(folder)))
                    .orElseGet(() -> new BlobService(nodes, transport));
        });
    }

    /** Per-space {@link BlobService} cache (see {@link #blobsFor}); cleared when {@link #boundSession} changes. */
    private static final Map<ProjectSpace, BlobService> services = new java.util.concurrent.ConcurrentHashMap<>();
    private static RepositorySession boundSession;

    /**
     * The live footprint of the local attachment caches across every open project space, in bytes — the desktop's
     * "derived cache" the Manage Local Data view accounts for (ADR 0016). Sums the per-space {@link BlobService} caches
     * (attachments are cached per space, not once per workspace), so it reflects only spaces the session has touched.
     */
    public static synchronized long cachedBytes() {
        return services.values().stream().mapToLong(BlobService::cacheBytes).sum();
    }

    /**
     * Drops every per-space attachment cache — the safe, derived-only "Clear caches" lever (ADR 0016): the bytes are
     * re-fetchable from the server on next open and no uncommitted edit is touched. Returns the footprint cleared, for
     * the caller to report.
     */
    public static synchronized long clearAllCaches() {
        long freed = cachedBytes();
        services.values().forEach(BlobService::clearCache);
        return freed;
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
