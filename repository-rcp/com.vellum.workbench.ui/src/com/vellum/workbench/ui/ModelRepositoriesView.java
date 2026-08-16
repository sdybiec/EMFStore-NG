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
 * <p>The tree shape mirrors a collaboration server: one root per connection (leaving room for several servers
 * later), projects beneath. Project rows are {@link RemoteProjectEntry} so the M4 context-menu commands (Checkout,
 * Checkout Branch, Delete on server, Project properties) enable on them; the New Project / New Local Project
 * commands sit on the root. Presentation only — what the server holds and which projects are local is the
 * view-model's.
 */
public final class ModelRepositoriesView extends ViewPart {

    public static final String ID = "com.vellum.workbench.ui.modelRepositories";

    // A transient listing failure on connect is logged to the platform log (ADR 0010, via the OSGi Log Service);
    // the user can reconnect once the server is reachable.
    private static final PlatformLog LOG = PlatformLog.forClass(ModelRepositoriesView.class);

    private TreeViewer viewer;
    private ModelRepositoriesModel model;
    private Image serverImage;
    private Image projectImage;
    private final Runnable sessionListener = this::onSessionChangedAsync;
    private final Runnable modelListener = this::refreshRowsAsync;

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
            return input instanceof RepositoryRoot root ? new Object[] {root.server()} : new Object[0];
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

    /** (Re)binds the view to the current session; called on startup and whenever the session changes. */
    private void bindSession() {
        detachModel();
        RemoteRoles.clear(); // roles are per-connection; drop them and re-resolve for whatever we bind to now
        RepositorySession session = WorkbenchSession.repositorySession();
        WorkspaceModel workspace = WorkbenchSession.workspaceModel();
        if (session == null || workspace == null) {
            model = null;
            setInput(null);
            return;
        }
        model = new ModelRepositoriesModel(session.connection(), session.repositories(), workspace);
        model.addChangeListener(modelListener);
        // Never let a listing failure escape view creation. If the server is unreachable or rejects us (e.g. it went
        // away during a long idle period), render the server row with no projects rather than throwing an unhandled
        // exception out of createPartControl — which surfaces as a raw stack in the view. The user can retry with a
        // reconnect once it is reachable; a successful refresh replaces the empty rows.
        try {
            model.refresh();
            setInput(rootFor(session));
            resolveRolesAsync();
        } catch (RuntimeException listingUnavailable) {
            LOG.warn(() -> "Model Repositories listing unavailable for " + session.connection().server().id(),
                    listingUnavailable);
            setInput(rootFor(session)); // the server node with whatever the model last held (empty on first bind)
        }
    }

    /**
     * Resolves the caller's role for each listed project off the UI thread (an ACL read per project), caches it in
     * {@link RemoteRoles}, and asks the workbench to re-evaluate the role-based command enablement once done. Kept
     * off the UI thread so listing stays instant; until a role lands, {@link RemoteRoles} reports the READER default.
     */
    private void resolveRolesAsync() {
        ModelRepositoriesModel current = model;
        if (current == null) {
            return;
        }
        var entries = current.entries();
        Thread resolver = new Thread(() -> {
            for (RemoteProjectEntry entry : entries) {
                try {
                    RemoteRoles.put(entry.projectId(), current.roleOf(entry.projectId()));
                } catch (RuntimeException unresolved) {
                    // leave the READER default for this project — Delete stays disabled, Properties stays enabled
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

    private void detachModel() {
        if (model != null) {
            model.removeChangeListener(modelListener);
            model = null;
        }
    }

    /** Refreshes the view; safe to call from the {@code refresh} action. */
    public void refresh() {
        RepositorySession session = WorkbenchSession.repositorySession();
        if (model != null && session != null) {
            model.refresh();
            setInput(rootFor(session));
        }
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

    /** Builds the server root node from the current model rows and the connection's server identity. */
    private RepositoryServerNode rootFor(RepositorySession session) {
        return new RepositoryServerNode(serverLabel(session.connection().server()), model.entries());
    }

    /** The server root label: {@code host} plus, when the configured server name differs, {@code [name]}. */
    private static String serverLabel(ServerInfo server) {
        String host = server.host();
        String id = server.id();
        return id != null && !id.isBlank() && !id.equals(host) ? host + " [" + id + "]" : host;
    }

    private void onSessionChangedAsync() {
        runOnViewer(this::bindSession);
    }

    private void refreshRowsAsync() {
        runOnViewer(() -> {
            RepositorySession session = WorkbenchSession.repositorySession();
            if (model != null && session != null) {
                setInput(rootFor(session));
            }
        });
    }

    private void setInput(RepositoryServerNode root) {
        if (viewer != null && !viewer.getControl().isDisposed()) {
            // Wrap in a holder so the server node is a tree element, never the viewer input itself — see
            // ServerTreeContent for why the input must differ from any node in the tree.
            viewer.setInput(root == null ? null : new RepositoryRoot(root));
        }
    }

    /**
     * The viewer's input: a holder around the server root node. It exists only to be a distinct object from every node
     * shown in the tree, so {@code AbstractTreeViewer} resolves the server node's children through {@code getChildren}
     * (the projects) rather than, because the node equalled the input, back through {@code getElements} (itself).
     */
    private record RepositoryRoot(RepositoryServerNode server) {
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
        detachModel();
        if (serverImage != null) {
            serverImage.dispose();
        }
        if (projectImage != null) {
            projectImage.dispose();
        }
        super.dispose();
    }
}
