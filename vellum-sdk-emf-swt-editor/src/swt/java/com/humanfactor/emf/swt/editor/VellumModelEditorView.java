package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.model.ModelElementId;

import java.util.Collection;
import java.util.Collections;
import java.util.function.Consumer;

import org.eclipse.emf.common.command.Command;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.edit.command.CreateChildCommand;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.provider.AdapterFactoryItemDelegator;

import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IMenuManager;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.viewers.ITreeContentProvider;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.jface.viewers.TreeViewer;

import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Menu;

/**
 * The JFace {@link TreeViewer} over a {@link VellumEmfEditingSession} — the SWT half of the editor, compiled only under
 * the {@code swt} profile (see the module pom). It renders the model through the EMF.Edit {@code ItemProvider}s the
 * session composed (labels, tree structure), edits it through the session's command stack — so every change is recorded
 * to the Vellum {@link com.humanfactor.emf.repository.client.ProjectSpace} pending log — and reports the selected
 * element so a {@code PresenceManager} can announce per-element presence (feature 3).
 *
 * <p>The content and label providers wrap the SWT-free {@link AdapterFactoryItemDelegator} directly (rather than the
 * {@code AdapterFactoryContentProvider}/{@code LabelProvider} in {@code org.eclipse.emf.edit.ui}) — so the module needs
 * only JFace, SWT and {@code org.eclipse.emf.edit}, all of which resolve from Maven, and not {@code emf.edit.ui}, which
 * is p2-only. That drops ItemProvider <em>icons</em> (their EMF→SWT image conversion is what {@code emf.edit.ui} adds);
 * to restore them, swap these two inner providers for {@code emf.edit.ui}'s when you build against a p2 target platform.
 */
public final class VellumModelEditorView {

    private final VellumEmfEditingSession session;
    private final AdapterFactoryItemDelegator delegator; // labels + tree structure over the composed ItemProviders
    private TreeViewer viewer;
    private Consumer<ModelElementId> onElementSelected = id -> { };

    public VellumModelEditorView(VellumEmfEditingSession session) {
        this.session = session;
        this.delegator = new AdapterFactoryItemDelegator(session.adapterFactory());
    }

    /** Build the tree in {@code parent}. The tree's root input is the {@code XMIResource}, as in the generated editor. */
    public Control createControl(Composite parent) {
        viewer = new TreeViewer(parent, SWT.MULTI | SWT.H_SCROLL | SWT.V_SCROLL);
        viewer.setContentProvider(new ModelContentProvider());
        viewer.setLabelProvider(new ModelLabelProvider());
        viewer.setUseHashlookup(true);
        viewer.setInput(session.resource());

        // Repaint on any model change — local command-stack edits and applied remote updates alike. The recorder's
        // change listener may fire off the UI thread (a remote apply), so marshal onto the display.
        session.space().addChangeListener(this::refreshAsync);

        // Per-element presence (feature 3): report the selected element's id; the caller wires it to
        // PresenceManager.announceHere(projectId, id).
        viewer.addSelectionChangedListener(event -> {
            ModelElementId id = selectedElementId((IStructuredSelection) event.getSelection());
            if (id != null) {
                onElementSelected.accept(id);
            }
        });

        installNewChildMenu();
        return viewer.getControl();
    }

    public TreeViewer viewer() {
        return viewer;
    }

    /** Register a per-element presence sink; called with the selected element's id on every selection change. */
    public void onElementSelected(Consumer<ModelElementId> sink) {
        this.onElementSelected = sink == null ? id -> { } : sink;
    }

    /** Refresh the tree on the UI thread — call after {@link VellumEmfEditingSession#applyIncoming} / a reload. */
    public void refresh() {
        if (viewer != null && !viewer.getControl().isDisposed()) {
            viewer.refresh();
        }
    }

    private void refreshAsync() {
        if (viewer == null || viewer.getControl().isDisposed()) {
            return;
        }
        Display display = viewer.getControl().getDisplay();
        display.asyncExec(this::refresh);
    }

    /** The Vellum id of the selected {@link EObject}, or {@code null} for a non-element / empty selection. */
    private ModelElementId selectedElementId(IStructuredSelection selection) {
        if (selection == null || !(selection.getFirstElement() instanceof EObject element)) {
            return null;
        }
        String id = session.resource().getID(element);
        return id == null ? null : ModelElementId.fromString(id);
    }

    /**
     * A New Child context menu populated from the editing domain's child descriptors for the selected owner — the
     * canonical EMF.Edit editing affordance. Each command runs through {@link VellumEmfEditingSession#commandStack()},
     * so the create is recorded to the pending log (and is undoable) exactly like any other edit.
     */
    private void installNewChildMenu() {
        MenuManager menuManager = new MenuManager("#PopupMenu");
        menuManager.setRemoveAllWhenShown(true);
        menuManager.addMenuListener(this::fillNewChildMenu);
        Menu menu = menuManager.createContextMenu(viewer.getControl());
        viewer.getControl().setMenu(menu);
    }

    private void fillNewChildMenu(IMenuManager manager) {
        if (!(((IStructuredSelection) viewer.getSelection()).getFirstElement() instanceof EObject owner)) {
            return;
        }
        AdapterFactoryEditingDomain domain = session.editingDomain();
        Collection<?> descriptors = domain.getNewChildDescriptors(owner, null);
        for (Object descriptor : descriptors) {
            manager.add(new Action("New " + delegator.getText(descriptor)) {
                @Override
                public void run() {
                    Command create = CreateChildCommand.create(domain, owner, descriptor, Collections.singleton(owner));
                    session.commandStack().execute(create); // -> notification -> recorder -> ProjectSpace.record(op)
                }
            });
        }
    }

    /** Tree structure from the composed ItemProviders, via the SWT-free delegator (no emf.edit.ui). */
    private final class ModelContentProvider implements ITreeContentProvider {
        @Override
        public Object[] getElements(Object input) {
            return delegator.getElements(input).toArray();
        }

        @Override
        public Object[] getChildren(Object element) {
            return delegator.getChildren(element).toArray();
        }

        @Override
        public Object getParent(Object element) {
            return delegator.getParent(element);
        }

        @Override
        public boolean hasChildren(Object element) {
            return delegator.hasChildren(element);
        }
    }

    /** Labels from the composed ItemProviders (text only; icons live in emf.edit.ui — see the class note). */
    private final class ModelLabelProvider extends LabelProvider {
        @Override
        public String getText(Object element) {
            return delegator.getText(element);
        }
    }
}
