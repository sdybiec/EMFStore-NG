package com.vellum.workbench.ui.providers;

import com.humanfactor.emf.repository.client.workspace.directory.DirNode;
import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.clientkit.ProjectNode;
import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.eclipse.jface.viewers.ITreeContentProvider;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.jface.viewers.Viewer;
import org.eclipse.swt.widgets.Control;

/**
 * Lazy tree content over the {@link WorkspaceModel} (drill-down {@code vellum-rcp-scaffolding-and-shell.md} §7):
 * workspace → projects → folders → models/files, pulling straight from {@code DirectoryFacade.list} with no
 * shadow tree. Folders are expanded on demand via {@link StructuredEntry}.
 *
 * <p>Materializing a project's space (snapshot read + pending-log replay) can be expensive for a large model, so
 * the first expansion of an unopened project does <em>not</em> block the UI thread: it returns a {@link LoadingNode}
 * placeholder and opens the project on a background thread, refreshing the node when the open completes. Once open,
 * a project's listings come straight from the in-memory directory and are served synchronously.
 */
public final class WorkspaceContentProvider implements ITreeContentProvider {

    private static final Object[] EMPTY = new Object[0];

    // A background project open that fails is logged here rather than through Platform.getLog: the Eclipse ILog/Status
    // types live in the org.eclipse.core.runtime package, which is split across several equinox bundles and so is
    // rejected on the JPMS module path ("accessible from more than one module"). System.Logger is a JDK type — no
    // OSGi import, no split package — and Equinox routes it to the platform log. It is an edge case anyway; the rest
    // of the UI bundle surfaces user-facing errors through JFace dialogs.
    private static final System.Logger LOG = System.getLogger(WorkspaceContentProvider.class.getName());

    // A single background thread is enough: opens are I/O-bound and serializing them avoids a burst of concurrent
    // snapshot reads if the user expands several projects at once. Daemon so it never keeps the workbench alive.
    private final ExecutorService opener = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "vellum-project-open");
        t.setDaemon(true);
        return t;
    });

    // UI-thread-only state: which projects have a background open in flight, and which failed to open (so a failed
    // project is not re-opened on every refresh — its placeholder is dropped and the error is logged once).
    private final Set<ProjectNode> opening = new HashSet<>();
    private final Set<ProjectNode> failed = new HashSet<>();

    private TreeViewer viewer;

    @Override
    public void inputChanged(Viewer newViewer, Object oldInput, Object newInput) {
        this.viewer = newViewer instanceof TreeViewer tree ? tree : null;
        opening.clear();
        failed.clear();
    }

    @Override
    public void dispose() {
        opener.shutdownNow(); // stop the background opener when the view (and its content provider) goes away
    }

    @Override
    public Object[] getElements(Object input) {
        if (input instanceof WorkspaceModel model) {
            return model.projects().toArray();
        }
        return EMPTY;
    }

    @Override
    public Object[] getChildren(Object parent) {
        if (parent instanceof ProjectNode project) {
            return childrenOfProject(project);
        }
        if (parent instanceof StructuredEntry entry && entry.node().kind() == NodeKind.FOLDER) {
            return wrap(entry.project(), entry.project().list(entry.node().path()));
        }
        return EMPTY;
    }

    private Object[] childrenOfProject(ProjectNode project) {
        if (project.isOpen()) {
            return wrap(project, project.list("")); // already materialized — cheap, synchronous
        }
        if (failed.contains(project)) {
            return EMPTY; // a prior open failed; do not spin re-opening it on every refresh
        }
        scheduleOpen(project);
        return new Object[] {new LoadingNode(project)};
    }

    /** Opens the project on the background thread once, then refreshes its node on the UI thread. */
    private void scheduleOpen(ProjectNode project) {
        if (!opening.add(project)) {
            return; // an open is already in flight for this project
        }
        opener.execute(() -> {
            Throwable error = null;
            try {
                project.open(); // the costly step; safe off the UI thread (ProjectNode.open is synchronized)
            } catch (RuntimeException | Error e) {
                error = e;
            }
            onOpened(project, error);
        });
    }

    /** Back on the UI thread: clear the in-flight flag, record failure if any, and refresh the project's subtree. */
    private void onOpened(ProjectNode project, Throwable error) {
        Control control = viewer == null ? null : viewer.getControl();
        if (control == null || control.isDisposed()) {
            return;
        }
        control.getDisplay().asyncExec(() -> {
            opening.remove(project);
            if (error != null) {
                failed.add(project);
                LOG.log(System.Logger.Level.ERROR,
                        "Could not open project '" + project.localName() + "' in the Model Explorer", error);
            }
            if (viewer != null && !viewer.getControl().isDisposed()) {
                viewer.refresh(project); // re-invokes getChildren: real children (or EMPTY on failure) replace the placeholder
            }
        });
    }

    @Override
    public Object getParent(Object element) {
        return null; // parent tracking is not needed for the flat refresh model
    }

    @Override
    public boolean hasChildren(Object element) {
        if (element instanceof ProjectNode) {
            return true; // may be empty; the navigator shows an expandable node (open happens on expansion)
        }
        return element instanceof StructuredEntry entry && entry.node().kind() == NodeKind.FOLDER;
    }

    private static Object[] wrap(ProjectNode project, List<DirNode> nodes) {
        return nodes.stream().map(n -> new StructuredEntry(project, n)).toArray();
    }
}
