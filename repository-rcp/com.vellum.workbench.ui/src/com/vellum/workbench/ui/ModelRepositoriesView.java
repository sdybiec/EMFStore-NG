package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import com.humanfactor.emf.repository.clientkit.repo.ModelRepositoriesModel;
import com.humanfactor.emf.repository.clientkit.repo.RemoteProjectEntry;
import com.vellum.workbench.ui.actions.RemoteRoles;
import com.vellum.workbench.ui.logging.PlatformLog;
import com.vellum.workbench.ui.session.RepositoryServerNode;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.action.Separator;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.jface.viewers.ITreeContentProvider;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.ui.IViewReference;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchActionConstants;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.part.ViewPart;
import org.eclipse.ui.plugin.AbstractUIPlugin;
import org.eclipse.ui.services.IEvaluationService;

/**
 * The Model Repositories view (M4; drill-down {@code vellum-rcp-model-repositories.md}): the connected server as a
 * tree — a server root node whose children are its projects (id, and whether the project is checked out locally) —
 * over the kit's {@link ModelRepositoriesModel}. It observes {@link WorkbenchSession#addSessionListener the
 * session}: empty until a user connects, then it builds the model from the published {@link RepositorySession} and
 * the local {@link WorkspaceModel} and refreshes when either changes.
 *
 * <p>The tree shape mirrors a collaboration server: <b>one root per connected server</b> (P1 multi-server; drill-down
 * {@code vellum-rcp-model-repositories-vs-emfstore.md} §9), projects beneath. Each root is backed by its own
 * {@link ModelRepositoriesModel} over that server's session. Project rows are {@link RemoteProjectEntry} so the M4
 * context-menu commands (Checkout, Checkout Branch, Delete on server, Project properties) enable on them; the New
 * Project / New Local Project commands sit on the root. Presentation only — what each server holds and which projects
 * are local is the view-model's.
 */
public final class ModelRepositoriesView extends ViewPart {

    public static final String ID = "com.vellum.workbench.ui.modelRepositories";

    // A transient listing failure on connect is logged to the platform log (ADR 0010, via the OSGi Log Service);
    // the user can reconnect once the server is reachable.
    private static final PlatformLog LOG = PlatformLog.forClass(ModelRepositoriesView.class);

    private TreeViewer viewer;
    private final List<Bound> bound = new ArrayList<>();
    private Image serverImage;
    private Image projectImage;
    private final Runnable sessionListener = this::onSessionChangedAsync;
    private final Runnable modelListener = this::refreshRowsAsync;

    /** A connected server bound into the tree: its session (for the root label) and its listing model. */
    private record Bound(RepositorySession session, ModelRepositoriesModel model) {
    }

    @Override
    public void createPartControl(Composite parent) {
        viewer = new TreeViewer(parent, SWT.BORDER | SWT.MULTI | SWT.V_SCROLL | SWT.H_SCROLL);
        serverImage = image("icons/server.svg");
        projectImage = image("icons/project.svg");
        viewer.setContentProvider(new ServerTreeContent());
        viewer.setLabelProvider(new ServerTreeLabels());
        // Expand the server root so its projects show without a manual twistie. Two levels (server → projects) is the
        // whole tree; a fixed depth also keeps auto-expand bounded regardless of the content.
        viewer.setAutoExpandLevel(2);

        bindSession();
        WorkbenchSession.addSessionListener(sessionListener);
        createContextMenu();
        getSite().setSelectionProvider(viewer);
    }

    /**
     * Content: the viewer's <em>input</em> is a {@link RepositoryRoot} holder; the server node is its single root
     * element, and that node's children are the project rows.
     *
     * <p>The holder matters. {@code AbstractTreeViewer.getRawChildren} resolves the children of any node that equals
     * the viewer's <em>input</em> through {@link #getElements}, and the children of every other node through
     * {@link #getChildren}. If the input WERE the {@link RepositoryServerNode} itself (and {@code getElements}
     * returned that node), then expanding the server node — which equals the input — would go back through
     * {@code getElements} and yield the server node again: the node becomes its own child, an infinitely deep
     * {@code localhost → localhost → …} tree. Under {@code ALL_LEVELS} auto-expand that unbounded recursion is exactly
     * what overflowed the native Windows tree control (COMCTL32, {@code STATUS_STACK_OVERFLOW}). Keeping the input a
     * distinct holder means the server node is only ever reached as a child, through {@code getChildren}.
     */
    private static final class ServerTreeContent implements ITreeContentProvider {
        @Override
        public Object[] getElements(Object input) {
            return input instanceof RepositoryRoot root ? root.servers().toArray() : new Object[0];
        }

        @Override
        public Object[] getChildren(Object parent) {
            return parent instanceof RepositoryServerNode server ? server.projects().toArray() : new Object[0];
        }

        @Override
        public Object getParent(Object element) {
            return null;
        }

        @Override
        public boolean hasChildren(Object element) {
            return element instanceof RepositoryServerNode server && !server.projects().isEmpty();
        }
    }

    /** Labels: the server root shows its host/name; each project shows its id, decorated when checked out locally. */
    private final class ServerTreeLabels extends LabelProvider {
        @Override
        public String getText(Object element) {
            if (element instanceof RepositoryServerNode server) {
                return server.label();
            }
            if (element instanceof RemoteProjectEntry entry) {
                return entry.checkedOutLocally() ? entry.projectId() + "  (checked out)" : entry.projectId();
            }
            return String.valueOf(element);
        }

        @Override
        public Image getImage(Object element) {
            if (element instanceof RepositoryServerNode) {
                return serverImage;
            }
            return element instanceof RemoteProjectEntry ? projectImage : null;
        }
    }

    private void createContextMenu() {
        MenuManager menuManager = new MenuManager("#PopupMenu");
        menuManager.setRemoveAllWhenShown(true);
        menuManager.addMenuListener(manager ->
                // M4 actions (Checkout / Checkout Branch / Delete / Properties / New Project) target the additions group.
                manager.add(new Separator(IWorkbenchActionConstants.MB_ADDITIONS)));
        Menu menu = menuManager.createContextMenu(viewer.getControl());
        viewer.getControl().setMenu(menu);
        getSite().registerContextMenu(menuManager, viewer);
    }

    /** (Re)binds the view to the currently connected servers; called on startup and whenever the session set changes. */
    private void bindSession() {
        detachModels();
        RemoteRoles.clear(); // roles are per-connection; drop them and re-resolve for whatever we bind to now
        WorkspaceModel workspace = WorkbenchSession.workspaceModel();
        List<RepositorySession> sessions = WorkbenchSession.repositorySessions();
        if (workspace == null || sessions.isEmpty()) {
            setInput(null);
            return;
        }
        // Build one bound (session, model) per connected server. A per-server listing failure is contained: that
        // server's root renders empty (a stale/unreachable server never blanks the others), the failure is logged, and
        // a later refresh replaces the empty rows once it is reachable.
        for (RepositorySession session : sessions) {
            ModelRepositoriesModel model = new ModelRepositoriesModel(
                    session.connection(), session.repositories(), workspace);
            model.addChangeListener(modelListener);
            try {
                model.refresh();
            } catch (RuntimeException listingUnavailable) {
                LOG.warn(() -> "Model Repositories listing unavailable for " + session.connection().server().id(),
                        listingUnavailable);
            }
            bound.add(new Bound(session, model));
        }
        setInput(currentRoots());
        resolveRolesAsync();
    }

    /**
     * Resolves the caller's role for each listed project off the UI thread (an ACL read per project), caches it in
     * {@link RemoteRoles}, and asks the workbench to re-evaluate the role-based command enablement once done. Kept
     * off the UI thread so listing stays instant; until a role lands, {@link RemoteRoles} reports the READER default.
     */
    private void resolveRolesAsync() {
        List<Bound> current = List.copyOf(bound);
        if (current.isEmpty()) {
            return;
        }
        Thread resolver = new Thread(() -> {
            for (Bound b : current) {
                for (RemoteProjectEntry entry : b.model().entries()) {
                    try {
                        RemoteRoles.put(entry.projectId(), b.model().roleOf(entry.projectId()));
                    } catch (RuntimeException unresolved) {
                        // leave the READER default for this project — Delete stays disabled, Properties stays enabled
                    }
                }
            }
            runOnViewer(this::requestRoleReevaluation);
        }, "vellum-remote-roles");
        resolver.setDaemon(true);
        resolver.start();
    }

    private void requestRoleReevaluation() {
        IEvaluationService service = getSite().getService(IEvaluationService.class);
        if (service != null) {
            service.requestEvaluation("com.vellum.workbench.ui.remoteRole");
        }
    }

    private void detachModels() {
        for (Bound b : bound) {
            b.model().removeChangeListener(modelListener);
        }
        bound.clear();
    }

    /** Refreshes every bound server; safe to call from the {@code refresh} action. */
    public void refresh() {
        if (bound.isEmpty()) {
            return;
        }
        for (Bound b : bound) {
            b.model().refresh();
        }
        setInput(currentRoots());
    }

    /**
     * Re-lists the server catalog in every open Model Repositories view — the hook a Share calls so the freshly
     * promoted project appears without waiting for a reconnect. The view does not observe the workspace (the server's
     * project list is authoritative and only a server round-trip reveals a new one), so a Share, which adds a project
     * on the server, has to nudge it. Runs on the UI thread against whatever views are currently open; a no-op when
     * none are (nothing to update) or the workbench is not running (headless).
     */
    public static void refreshAllAsync() {
        if (!PlatformUI.isWorkbenchRunning()) {
            return;
        }
        IWorkbench workbench = PlatformUI.getWorkbench();
        workbench.getDisplay().asyncExec(() -> {
            for (IWorkbenchWindow window : workbench.getWorkbenchWindows()) {
                for (IWorkbenchPage page : window.getPages()) {
                    IViewReference ref = page.findViewReference(ID);
                    if (ref != null && ref.getView(false) instanceof ModelRepositoriesView view) {
                        view.refresh();
                    }
                }
            }
        });
    }

    /** Builds one server root node per bound server, from its listed rows and its connection's server identity. */
    private List<RepositoryServerNode> currentRoots() {
        List<RepositoryServerNode> roots = new ArrayList<>(bound.size());
        for (Bound b : bound) {
            roots.add(new RepositoryServerNode(
                    b.session(), serverLabel(b.session().connection().server()), b.model().entries()));
        }
        return roots;
    }

    /** The session of the server that lists {@code entry}, or {@code null} if this view does not hold it. */
    private RepositorySession sessionOwning(RemoteProjectEntry entry) {
        for (Bound b : bound) {
            if (b.model().entries().contains(entry)) {
                return b.session();
            }
        }
        return null;
    }

    /**
     * Resolves which connected server owns {@code entry} — the session a command should act on, so a Checkout/Delete on
     * a project under one server root never targets a different server (P2 multi-server; drill-down
     * {@code vellum-rcp-model-repositories-vs-emfstore.md} §9.2). Searches the open Model Repositories view(s); returns
     * {@code null} when none holds it (the caller falls back to the active session).
     */
    public static RepositorySession sessionFor(RemoteProjectEntry entry) {
        if (entry == null || !PlatformUI.isWorkbenchRunning()) {
            return null;
        }
        IWorkbench workbench = PlatformUI.getWorkbench();
        for (IWorkbenchWindow window : workbench.getWorkbenchWindows()) {
            for (IWorkbenchPage page : window.getPages()) {
                IViewReference ref = page.findViewReference(ID);
                if (ref != null && ref.getView(false) instanceof ModelRepositoriesView view) {
                    RepositorySession owner = view.sessionOwning(entry);
                    if (owner != null) {
                        return owner;
                    }
                }
            }
        }
        return null;
    }

    /**
     * The server root label: {@code host:port} (the port disambiguates two roots on the same host — e.g. two local
     * servers), plus, when the configured server name differs from the host, {@code [name]}.
     */
    private static String serverLabel(ServerInfo server) {
        String base = server.host() + ":" + server.port();
        String id = server.id();
        return id != null && !id.isBlank() && !id.equals(server.host()) ? base + " [" + id + "]" : base;
    }

    private void onSessionChangedAsync() {
        runOnViewer(this::bindSession);
    }

    private void refreshRowsAsync() {
        runOnViewer(() -> {
            if (!bound.isEmpty()) {
                setInput(currentRoots());
            }
        });
    }

    private void setInput(List<RepositoryServerNode> roots) {
        if (viewer != null && !viewer.getControl().isDisposed()) {
            // Wrap in a holder so the server nodes are tree elements, never the viewer input itself — see
            // ServerTreeContent for why the input must differ from any node in the tree.
            viewer.setInput(roots == null || roots.isEmpty() ? null : new RepositoryRoot(roots));
        }
    }

    /**
     * The viewer's input: a holder around the server root nodes. It exists only to be a distinct object from every node
     * shown in the tree, so {@code AbstractTreeViewer} resolves each server node's children through {@code getChildren}
     * (the projects) rather than, because a node equalled the input, back through {@code getElements} (itself).
     */
    private record RepositoryRoot(List<RepositoryServerNode> servers) {
    }

    private void runOnViewer(Runnable action) {
        if (viewer == null || viewer.getControl().isDisposed()) {
            return;
        }
        viewer.getControl().getDisplay().asyncExec(() -> {
            if (!viewer.getControl().isDisposed()) {
                action.run();
            }
        });
    }

    private static Image image(String path) {
        ImageDescriptor descriptor = AbstractUIPlugin.imageDescriptorFromPlugin("com.vellum.workbench.ui", path);
        return descriptor == null ? null : descriptor.createImage();
    }

    @Override
    public void setFocus() {
        viewer.getControl().setFocus();
    }

    @Override
    public void dispose() {
        WorkbenchSession.removeSessionListener(sessionListener);
        RemoteRoles.clear();
        detachModels();
        if (serverImage != null) {
            serverImage.dispose();
        }
        if (projectImage != null) {
            projectImage.dispose();
        }
        super.dispose();
    }
}
