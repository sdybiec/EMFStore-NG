package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.WorkspaceEvent;
import com.humanfactor.emf.repository.clientkit.WorkspaceListener;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.common.ui.URIEditorInput;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;

/**
 * <b>Closes the editors of a project removed from the workspace</b>, of either kind, in either mode.
 *
 * <p>Removing a project closes its space on purpose: a closed space refuses an edit rather than record it into a fork
 * nobody reads ({@code WorkspaceView#dropNodes}). Nothing closed the editors showing it, so an editor left open kept an
 * editable model that belonged to nothing, and its next edit was refused by a recorder whose failure, unless it is a
 * stale edit, goes only to the log ({@link RecorderSettings}). With a live model the edit is in the model before the
 * refusal, so the editor's display was wrong as well as unrecorded. {@code RemovingAProjectClosesItsEditorsTest}.
 *
 * <p>Editors are found by their <em>input</em>, not their part, so an editor the workbench has not restored yet is
 * closed too: a {@link ReflectiveModelEditorInput} names its project, and a generated editor's {@code vellum:} URI does
 * ({@link VellumModelUri}). Installed once, from the first space that opens ({@link StructuredSpaces#opened}), which
 * is the first moment this bundle can be sure the workspace exists.
 */
final class EditorsOfRemovedProjects implements WorkspaceListener {

    private static volatile boolean installed;

    private EditorsOfRemovedProjects() {
    }

    /** Listens to the workspace for removals, once. */
    static void ensureInstalled() {
        if (installed) {
            return;
        }
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        if (workspace == null) {
            return; // asked again at the next space that opens
        }
        synchronized (EditorsOfRemovedProjects.class) {
            if (!installed) {
                workspace.addListener(new EditorsOfRemovedProjects());
                installed = true;
            }
        }
    }

    @Override
    public void workspaceChanged(WorkspaceEvent event) {
        if (event.kind() != WorkspaceEvent.Kind.PROJECT_REMOVED || event.project() == null
                || !PlatformUI.isWorkbenchRunning()) {
            return;
        }
        String projectId = event.project().projectId();
        Display display = PlatformUI.getWorkbench().getDisplay();
        if (Display.getCurrent() == display) {
            closeEditorsOf(projectId);
        } else {
            display.asyncExec(() -> closeEditorsOf(projectId));
        }
    }

    private static void closeEditorsOf(String projectId) {
        IWorkbench workbench = PlatformUI.getWorkbench();
        for (IWorkbenchWindow window : workbench.getWorkbenchWindows()) {
            for (IWorkbenchPage page : window.getPages()) {
                List<IEditorReference> showing = new ArrayList<>();
                for (IEditorReference reference : page.getEditorReferences()) {
                    if (projectId.equals(projectOf(reference))) {
                        showing.add(reference);
                    }
                }
                if (!showing.isEmpty()) {
                    page.closeEditors(showing.toArray(IEditorReference[]::new), false);
                }
            }
        }
    }

    /** The project an editor's input names, or null when it is not one of a checked-out model's editors. */
    private static String projectOf(IEditorReference reference) {
        IEditorInput input;
        try {
            input = reference.getEditorInput();
        } catch (PartInitException unreadable) {
            return null;
        }
        if (input instanceof ReflectiveModelEditorInput reflective) {
            return reflective.isReadOnly() ? null : reflective.projectId(); // a historical version is not the project
        }
        if (input instanceof URIEditorInput uriInput && uriInput.getURI() != null
                && VellumModelUri.SCHEME.equals(uriInput.getURI().scheme())) {
            return VellumModelUri.parse(uriInput.getURI()).projectId();
        }
        return null;
    }
}
