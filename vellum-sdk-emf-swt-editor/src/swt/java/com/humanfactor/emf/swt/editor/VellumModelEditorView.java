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
import org.eclipse.emf.edit.ui.provider.AdapterFactoryContentProvider;
import org.eclipse.emf.edit.ui.provider.AdapterFactoryLabelProvider;

import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IMenuManager;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.TreeViewer;

import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Menu;

/**
 * The JFace {@link TreeViewer} over a {@link VellumEmfEditingSession} — the SWT half of the editor, compiled only under
 * the {@code swt} profile (see the module pom). It renders the model through the EMF.Edit {@code ItemProvider}s the
 * session composed (labels, icons, tree structure), edits it through the session's command stack — so every change is
 * recorded to the Vellum {@link com.humanfactor.emf.repository.client.ProjectSpace} pending log — and reports the
 * selected element so a {@code PresenceManager} can announce per-element presence (feature 3).
 *
 * <p>It carries no Vellum knowledge of its own: it reads {@link VellumEmfEditingSession#adapterFactory()},
 * {@link VellumEmfEditingSession#editingDomain()} and {@link VellumEmfEditingSession#resource()} and is otherwise a
 * stock EMF.Edit tree — the same wiring the RCP {@code ReflectiveModelEditor} does inside a workbench part, in a plain
 * {@code Composite} instead.
 */
public final class VellumModelEditorView {

    private final VellumEmfEditingSession session;
    private final AdapterFactoryItemDelegator labels; // renders the New Child descriptors' text/icon
    private TreeViewer viewer;
    private Consumer<ModelElementId> onElementSelected = id -> { };

    public VellumModelEditorView(VellumEmfEditingSession session) {
        this.session = session;
        this.labels = new AdapterFactoryItemDelegator(session.adapterFactory());
    }

    /** Build the tree in {@code parent}. The tree's root input is the {@code XMIResource}, as in the generated editor. */
    public Control createControl(Composite parent) {
        viewer = new TreeViewer(parent, SWT.MULTI | SWT.H_SCROLL | SWT.V_SCROLL);
        viewer.setContentProvider(new AdapterFactoryContentProvider(session.adapterFactory()));
        viewer.setLabelProvider(new AdapterFactoryLabelProvider(session.adapterFactory()));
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
            manager.add(new Action("New " + labels.getText(descriptor)) {
                @Override
                public void run() {
                    Command create = CreateChildCommand.create(domain, owner, descriptor, Collections.singleton(owner));
                    session.commandStack().execute(create); // -> notification -> recorder -> ProjectSpace.record(op)
                }
            });
        }
    }
}
