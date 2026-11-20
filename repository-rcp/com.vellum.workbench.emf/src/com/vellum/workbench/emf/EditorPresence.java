package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.vellum.workbench.ui.providers.StructuredEntry;
import com.vellum.workbench.ui.providers.WorkspaceViewEditor;
import com.vellum.workbench.ui.services.PresenceService;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.ecore.xmi.XMLResource;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.ui.ISelectionListener;
import org.eclipse.ui.IWindowListener;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;

/**
 * Tells presence where the user is, from whatever part is active: the element selected in a model editor, or the row
 * selected in the Model Explorer.
 *
 * <p><b>Why editors now announce.</b> Only the Model Explorer used to, and only a project or a structure node, so opening
 * a library and working on its books told nobody anything finer than "in this project". An editor's selection is an
 * element of the model, and its id is the same in every client, so a peer can be shown on the model, folder and project
 * that hold it ({@code PresenceRollup}).
 *
 * <p><b>Which part wins.</b> A user has one location per project. The workbench's selection service reports the active
 * part's selection, and reports it again when a part becomes active, so the part the user is working in is the one that
 * speaks: clicking back into the Model Explorer moves the user back to the row selected there. It listens after the
 * selection settles ({@code addPostSelectionListener}), so arrowing through a long tree announces where the user stops.
 *
 * <p>Any editor works: the reflective editor says which project it edits, and a generated editor's resource carries a
 * {@code vellum:} URI that names it ({@link VellumModelUri}). An object with no id in its resource, or in no Vellum
 * project, announces nothing, which leaves the last location in place.
 */
public final class EditorPresence implements ISelectionListener {

    /** Where a selection puts the user: a project, and the element within it ({@code null} for the project itself). */
    public record Location(String projectId, ModelElementId element) {
    }

    private static final EditorPresence LISTENER = new EditorPresence();
    private static volatile boolean listening;

    private EditorPresence() {
    }

    /** Listens on every workbench window, present and future. On the UI thread, once. */
    static void install() {
        if (!PlatformUI.isWorkbenchRunning()) {
            return;
        }
        IWorkbench workbench = PlatformUI.getWorkbench();
        for (IWorkbenchWindow window : workbench.getWorkbenchWindows()) {
            window.getSelectionService().addPostSelectionListener(LISTENER);
        }
        workbench.addWindowListener(new IWindowListener() {
            @Override public void windowOpened(IWorkbenchWindow window) {
                window.getSelectionService().addPostSelectionListener(LISTENER);
            }

            @Override public void windowClosed(IWorkbenchWindow window) {
                window.getSelectionService().removePostSelectionListener(LISTENER);
            }

            @Override public void windowActivated(IWorkbenchWindow window) {
            }

            @Override public void windowDeactivated(IWorkbenchWindow window) {
            }
        });
        // Editor trees show who else is on their elements; redraw them whenever presence changes.
        PresenceService.get().addRefreshListener(() -> EditorTreePresence.redrawAll(workbench.getDisplay()));
        listening = true;
    }

    /** Whether start-up has installed the listener: the wiring, which no selection in a test can observe. */
    public static boolean isListening() {
        return listening;
    }

    @Override
    public void selectionChanged(IWorkbenchPart part, ISelection selection) {
        EditorTreePresence.attachTo(part); // the tree this part is showing now, decorated the first time it is shown
        Location location = locate(part, selection);
        if (location != null) {
            PresenceService.get().announceHere(location.projectId(), location.element());
        }
    }

    /**
     * Where {@code selection} in {@code part} puts the user, or {@code null} when it says nothing about that: an empty
     * or multiple selection, a local project, an object outside any Vellum project.
     */
    public static Location locate(Object part, ISelection selection) {
        if (!(selection instanceof IStructuredSelection structured) || structured.size() != 1) {
            return null;
        }
        Object selected = structured.getFirstElement();
        if (selected instanceof StructuredEntry entry) {
            return entry.project().state().isOnServer()
                    ? new Location(entry.project().projectId(), entry.node().id()) : null;
        }
        if (selected instanceof ProjectSpaceView project) {
            return project.state().isOnServer() ? new Location(project.projectId(), null) : null;
        }
        Object unwrapped = AdapterFactoryEditingDomain.unwrap(selected); // a feature-map row is a wrapper
        if (unwrapped instanceof FeatureMap.Entry entry) {
            unwrapped = entry.getValue();
        }
        if (!(unwrapped instanceof EObject object)) {
            return null;
        }
        Resource resource = object.eResource();
        String id = resource instanceof XMLResource xml ? xml.getID(object) : null;
        String projectId = part instanceof WorkspaceViewEditor editor ? editor.editingProjectId() : null;
        if (projectId == null && resource != null && VellumModelUri.isVellumUri(resource.getURI())) {
            projectId = VellumModelUri.parse(resource.getURI()).projectId();
        }
        return id == null || projectId == null ? null : new Location(projectId, ModelElementId.fromString(id));
    }
}
