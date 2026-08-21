package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.model.ModelElementId;

import java.util.Collection;
import java.util.Collections;
import java.util.function.Consumer;

import org.eclipse.emf.common.command.Command;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.edit.command.CopyToClipboardCommand;
import org.eclipse.emf.edit.command.CreateChildCommand;
import org.eclipse.emf.edit.command.CutToClipboardCommand;
import org.eclipse.emf.edit.command.PasteFromClipboardCommand;
import org.eclipse.emf.edit.command.RemoveCommand;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.provider.AdapterFactoryItemDelegator;
import org.eclipse.emf.edit.ui.action.RedoAction;
import org.eclipse.emf.edit.ui.action.UndoAction;
import org.eclipse.emf.edit.ui.provider.AdapterFactoryContentProvider;
import org.eclipse.emf.edit.ui.provider.AdapterFactoryLabelProvider;
import org.eclipse.emf.edit.ui.view.ExtendedPropertySheetPage;

import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IMenuManager;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.action.Separator;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.TreeViewer;

import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Menu;

/**
 * The JFace {@link TreeViewer} + property sheet over a {@link VellumEmfEditingSession} — the SWT half of the editor,
 * compiled only under the {@code swt} profile (see the module pom). It uses {@code org.eclipse.emf.edit.ui} so the
 * editor gets the full EMF.Edit UI: ItemProvider labels <em>and icons</em> ({@link AdapterFactoryLabelProvider}), an
 * {@link ExtendedPropertySheetPage} with cell editors driven by the ItemProviders' property descriptors, and ready-made
 * {@link UndoAction}/{@link RedoAction} bound to the command stack — alongside Cut/Copy/Paste/New Child run as EMF
 * commands. Every edit flows through the session's command stack, so it is recorded to the Vellum
 * {@link com.humanfactor.emf.repository.client.ProjectSpace} pending log and is undoable.
 *
 * <p>{@code emf.edit.ui} (and its sibling {@code emf.common.ui}) are p2-only; the module mirrors them into the local
 * Maven repo — see the {@code swt} profile note. Selection is reported as a {@link ModelElementId} for per-element
 * presence (feature 3). This is the same wiring the RCP {@code ReflectiveModelEditor}/generated {@code EXTLibraryEditor}
 * do inside a workbench part, hosted in plain {@code Composite}s instead.
 */
public final class VellumModelEditorView {

    private final VellumEmfEditingSession session;
    private final AdapterFactoryItemDelegator delegator; // renders New Child descriptor labels

    private TreeViewer viewer;
    private ExtendedPropertySheetPage propertySheetPage;
    private UndoAction undoAction;
    private RedoAction redoAction;
    private Consumer<ModelElementId> onElementSelected = id -> { };

    public VellumModelEditorView(VellumEmfEditingSession session) {
        this.session = session;
        this.delegator = new AdapterFactoryItemDelegator(session.adapterFactory());
    }

    /** Build the model tree in {@code parent}. The tree's root input is the {@code XMIResource}. */
    public Control createTree(Composite parent) {
        viewer = new TreeViewer(parent, SWT.MULTI | SWT.H_SCROLL | SWT.V_SCROLL);
        viewer.setContentProvider(new AdapterFactoryContentProvider(session.adapterFactory()));
        viewer.setLabelProvider(new AdapterFactoryLabelProvider(session.adapterFactory())); // labels + icons
        viewer.setUseHashlookup(true);
        viewer.setInput(session.resource());

        undoAction = new UndoAction(session.editingDomain());
        redoAction = new RedoAction(session.editingDomain());

        // Repaint (and refresh action/property state) on any model change — local edits and applied remote updates.
        session.space().addChangeListener(this::onModelChangedAsync);

        // Per-element presence (feature 3) + keep the property sheet in sync with the tree selection.
        viewer.addSelectionChangedListener(event -> {
            IStructuredSelection selection = (IStructuredSelection) event.getSelection();
            if (propertySheetPage != null) {
                propertySheetPage.selectionChanged(null, selection); // standalone: no workbench part
            }
            ModelElementId id = selectedElementId(selection);
            if (id != null) {
                onElementSelected.accept(id);
            }
        });

        installContextMenu();
        return viewer.getControl();
    }

    /**
     * Build the EMF property sheet (with cell editors) in {@code parent} — place it beside {@link #createTree} in a
     * {@code SashForm}. Backed by the same ItemProviders, so a property edit runs on the command stack and is recorded.
     */
    public Control createPropertySheet(Composite parent) {
        propertySheetPage = new ExtendedPropertySheetPage(session.editingDomain());
        propertySheetPage.setPropertySourceProvider(new AdapterFactoryContentProvider(session.adapterFactory()));
        propertySheetPage.createControl(parent);
        return propertySheetPage.getControl();
    }

    public TreeViewer viewer() {
        return viewer;
    }

    public UndoAction undoAction() {
        return undoAction;
    }

    public RedoAction redoAction() {
        return redoAction;
    }

    /** Register a per-element presence sink; called with the selected element's id on every selection change. */
    public void onElementSelected(Consumer<ModelElementId> sink) {
        this.onElementSelected = sink == null ? id -> { } : sink;
    }

    /** Refresh the tree and re-evaluate undo/redo enablement on the UI thread. */
    public void refresh() {
        if (viewer != null && !viewer.getControl().isDisposed()) {
            viewer.refresh();
            if (undoAction != null) {
                undoAction.update();
            }
            if (redoAction != null) {
                redoAction.update();
            }
        }
    }

    private void onModelChangedAsync() {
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

    private IStructuredSelection selection() {
        return (IStructuredSelection) viewer.getSelection();
    }

    private void installContextMenu() {
        MenuManager menuManager = new MenuManager("#PopupMenu");
        menuManager.setRemoveAllWhenShown(true);
        menuManager.addMenuListener(this::fillContextMenu);
        Menu menu = menuManager.createContextMenu(viewer.getControl());
        viewer.getControl().setMenu(menu);
    }

    private void fillContextMenu(IMenuManager manager) {
        AdapterFactoryEditingDomain domain = session.editingDomain();
        IStructuredSelection selection = selection();
        Object first = selection.getFirstElement();

        if (first instanceof EObject owner) {
            for (Object descriptor : domain.getNewChildDescriptors(owner, null)) {
                manager.add(action("New " + delegator.getText(descriptor),
                        CreateChildCommand.create(domain, owner, descriptor, Collections.singleton(owner))));
            }
            manager.add(new Separator());
        }

        Collection<?> selected = selection.toList();
        manager.add(action("Cut", CutToClipboardCommand.create(domain, selected)));
        manager.add(action("Copy", CopyToClipboardCommand.create(domain, selected)));
        if (first instanceof EObject owner) {
            manager.add(action("Paste", PasteFromClipboardCommand.create(domain, owner, null)));
        }
        manager.add(action("Delete", RemoveCommand.create(domain, selected)));
        manager.add(new Separator());
        manager.add(undoAction);
        manager.add(redoAction);
    }

    /** A menu action that runs {@code command} on the session's command stack (recorded + undoable), then refreshes. */
    private Action action(String label, Command command) {
        return new Action(label) {
            @Override
            public boolean isEnabled() {
                return command != null && command.canExecute();
            }

            @Override
            public void run() {
                session.commandStack().execute(command); // -> notification -> recorder -> ProjectSpace.record(op)
                refresh();
            }
        };
    }
}
