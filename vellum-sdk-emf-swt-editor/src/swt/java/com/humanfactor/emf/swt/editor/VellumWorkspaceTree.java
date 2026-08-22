package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.client.workspace.directory.DirNode;
import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;

import java.util.Comparator;
import java.util.List;

import org.eclipse.jface.viewers.ITreeContentProvider;

/**
 * The workspace navigator's tree model: <b>workspace → projects → folders → models</b>. A project's folder/model
 * structure is the project's reserved-structure directory (spec §6), read lazily through
 * {@link ProjectSpaceView#list(String)} (which materializes the space on demand). Folders sort before models, each
 * group by name.
 *
 * <p>{@link StructEntry} pairs a {@link DirNode} with the {@link ProjectSpaceView} it belongs to, because a bare
 * {@code DirNode} carries no back-reference to its owning project — the same wrapper the RCP Model Explorer uses.
 */
record StructEntry(ProjectSpaceView project, DirNode node) {
    boolean isFolder() {
        return node.kind() == NodeKind.FOLDER;
    }

    boolean isModel() {
        return node.kind() == NodeKind.MODEL;
    }
}

final class VellumWorkspaceTreeContentProvider implements ITreeContentProvider {

    private static final Comparator<DirNode> ORDER = Comparator
            .comparing((DirNode n) -> n.kind() == NodeKind.FOLDER ? 0 : 1)
            .thenComparing(DirNode::name, String.CASE_INSENSITIVE_ORDER);

    @Override
    public Object[] getElements(Object input) {
        return input instanceof com.humanfactor.emf.repository.clientkit.WorkspaceView ws
                ? ws.projects().toArray()
                : new Object[0];
    }

    @Override
    public Object[] getChildren(Object parent) {
        if (parent instanceof ProjectSpaceView project) {
            return wrap(project, list(project, ""));
        }
        if (parent instanceof StructEntry entry && entry.isFolder()) {
            return wrap(entry.project(), list(entry.project(), entry.node().path()));
        }
        return new Object[0];
    }

    @Override
    public boolean hasChildren(Object element) {
        return getChildren(element).length > 0;
    }

    @Override
    public Object getParent(Object element) {
        return null;
    }

    private static Object[] wrap(ProjectSpaceView project, List<DirNode> nodes) {
        return nodes.stream().sorted(ORDER).map(node -> new StructEntry(project, node)).toArray();
    }

    /** The folder listing at {@code path}; empty (rather than throwing) if the project cannot be materialized. */
    private static List<DirNode> list(ProjectSpaceView project, String path) {
        try {
            return project.list(path);
        } catch (RuntimeException unavailable) {
            return List.of();
        }
    }
}
