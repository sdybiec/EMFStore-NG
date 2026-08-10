package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.client.workspace.directory.DirNode;
import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.clientkit.ProjectNode;
import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import java.util.List;
import org.eclipse.jface.viewers.ITreeContentProvider;

/**
 * Lazy tree content over the {@link WorkspaceModel} (drill-down {@code vellum-rcp-scaffolding-and-shell.md} §7):
 * workspace → projects → folders → models/files, pulling straight from {@code DirectoryFacade.list} with no
 * shadow tree. Folders are expanded on demand via {@link StructuredEntry}.
 */
public final class WorkspaceContentProvider implements ITreeContentProvider {

    private static final Object[] EMPTY = new Object[0];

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
            return wrap(project, project.list(""));
        }
        if (parent instanceof StructuredEntry entry && entry.node().kind() == NodeKind.FOLDER) {
            return wrap(entry.project(), entry.project().list(entry.node().path()));
        }
        return EMPTY;
    }

    @Override
    public Object getParent(Object element) {
        return null; // parent tracking is not needed for the flat refresh model
    }

    @Override
    public boolean hasChildren(Object element) {
        if (element instanceof ProjectNode) {
            return true; // may be empty; the navigator shows an expandable node
        }
        return element instanceof StructuredEntry entry && entry.node().kind() == NodeKind.FOLDER;
    }

    private static Object[] wrap(ProjectNode project, List<DirNode> nodes) {
        return nodes.stream().map(n -> new StructuredEntry(project, n)).toArray();
    }
}
