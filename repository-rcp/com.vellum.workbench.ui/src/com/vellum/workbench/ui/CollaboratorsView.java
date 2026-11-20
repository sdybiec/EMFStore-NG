package com.vellum.workbench.ui;

import com.vellum.workbench.ui.services.Collaborators;
import com.vellum.workbench.ui.services.PresenceService;
import java.util.List;
import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.jface.viewers.ITreeContentProvider;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.part.ViewPart;
import org.eclipse.ui.plugin.AbstractUIPlugin;

/**
 * Who else is working in your server projects, and where.
 *
 * <p>Presence used to be visible only as decorations on Model Explorer rows, which answer "who is in this?" for a
 * row you are already looking at, and never "where is Alice?". This view answers the second: each server project
 * someone else is in, each person in it, and where they are in words ("Book Dune in Library/Gutenberg Library").
 * Double-click a person, or choose <i>Show in Model Explorer</i>, to select the row that holds their place.
 *
 * <p>It reads {@link PresenceService#collaborators()}, the snapshot the decorator's refresh builds on the UI thread,
 * and redraws after each refresh. So the view and the decorations always agree, and the view reads no project.
 *
 * <p>When the list is empty the view says why: nobody else is here, or this server offers no presence at all, which
 * look the same otherwise.
 */
public final class CollaboratorsView extends ViewPart {

    public static final String ID = "com.vellum.workbench.ui.collaborators";

    static final String NOBODY = "Nobody else is in your server projects right now.";
    static final String UNAVAILABLE = "This server does not offer presence, so nobody can be shown here.";

    private TreeViewer viewer;
    private AutoCloseable subscription;
    private Image personImage;
    private Image projectImage;

    @Override
    public void createPartControl(Composite parent) {
        ImageDescriptor person =
                AbstractUIPlugin.imageDescriptorFromPlugin("com.vellum.workbench.ui", "icons/collaborator.svg");
        personImage = person == null ? null : person.createImage(false);
        ImageDescriptor project =
                AbstractUIPlugin.imageDescriptorFromPlugin("com.vellum.workbench.ui", "icons/project.svg");
        projectImage = project == null ? null : project.createImage(false);

        viewer = new TreeViewer(parent, SWT.SINGLE | SWT.H_SCROLL | SWT.V_SCROLL);
        viewer.setContentProvider(new Content());
        viewer.setLabelProvider(new Labels());
        viewer.addDoubleClickListener(event -> showSelectedInModelExplorer());
        getSite().setSelectionProvider(viewer);

        Action show = new Action("Show in Model Explorer") {
            @Override
            public void run() {
                showSelectedInModelExplorer();
            }
        };
        MenuManager menu = new MenuManager();
        menu.add(show);
        viewer.getControl().setMenu(menu.createContextMenu(viewer.getControl()));

        subscription = PresenceService.get().addRefreshListener(this::refresh);
        refresh();
    }

    /** Redraws from the presence snapshot. On the UI thread. */
    void refresh() {
        PresenceService service = PresenceService.get();
        show(service.collaborators(), service.isUnavailable());
    }

    /** Shows {@code projects}, or says why there is nothing to show. Public so a test can draw known rows. */
    public void show(List<Collaborators.InProject> projects, boolean unavailable) {
        if (viewer == null || viewer.getControl().isDisposed()) {
            return;
        }
        viewer.setInput(projects);
        viewer.expandAll();
        setContentDescription(!projects.isEmpty() ? "" : unavailable ? UNAVAILABLE : NOBODY);
    }

    /** Selects the selected person's place, or their project, in the Model Explorer. */
    private void showSelectedInModelExplorer() {
        Object selected = ((IStructuredSelection) viewer.getSelection()).getFirstElement();
        String projectId = null;
        com.humanfactor.emf.repository.model.ModelElementId place = null;
        if (selected instanceof Collaborators.InProject project) {
            projectId = project.projectId();
        } else if (selected instanceof PersonRow row) {
            projectId = row.projectId();
            place = row.person().place();
        }
        if (projectId == null) {
            return;
        }
        try {
            IViewPart explorer = getSite().getPage().showView(ModelExplorerView.ID);
            if (explorer instanceof ModelExplorerView modelExplorer) {
                modelExplorer.reveal(projectId, place);
            }
        } catch (PartInitException failed) {
            // The Model Explorer could not be shown; there is nothing to reveal into.
        }
    }

    @Override
    public void setFocus() {
        viewer.getControl().setFocus();
    }

    @Override
    public void dispose() {
        if (subscription != null) {
            try {
                subscription.close();
            } catch (Exception ignored) {
                // unsubscribing cannot meaningfully fail
            }
        }
        if (personImage != null) {
            personImage.dispose();
        }
        if (projectImage != null) {
            projectImage.dispose();
        }
        super.dispose();
    }

    /** A person under their project: the row needs the project to reveal into. */
    record PersonRow(String projectId, Collaborators.Person person) {
    }

    private static final class Content implements ITreeContentProvider {

        @Override
        public Object[] getElements(Object input) {
            return input instanceof List<?> projects ? projects.toArray() : new Object[0];
        }

        @Override
        public Object[] getChildren(Object parent) {
            if (parent instanceof Collaborators.InProject project) {
                return project.people().stream().map(person -> new PersonRow(project.projectId(), person)).toArray();
            }
            return new Object[0];
        }

        @Override
        public Object getParent(Object element) {
            return null;
        }

        @Override
        public boolean hasChildren(Object element) {
            return element instanceof Collaborators.InProject project && !project.people().isEmpty();
        }
    }

    private final class Labels extends LabelProvider {

        @Override
        public String getText(Object element) {
            if (element instanceof Collaborators.InProject project) {
                int count = project.people().size();
                return project.projectName() + "  (" + count + (count == 1 ? " other)" : " others)");
            }
            if (element instanceof PersonRow row) {
                return row.person().username() + "  —  " + row.person().where();
            }
            return String.valueOf(element);
        }

        @Override
        public Image getImage(Object element) {
            return element instanceof PersonRow ? personImage : projectImage;
        }
    }
}
