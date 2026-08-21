package com.humanfactor.emf.swt.editor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.ui.action.CopyAction;
import org.eclipse.emf.edit.ui.action.CreateChildAction;
import org.eclipse.emf.edit.ui.action.CreateSiblingAction;
import org.eclipse.emf.edit.ui.action.CutAction;
import org.eclipse.emf.edit.ui.action.DeleteAction;
import org.eclipse.emf.edit.ui.action.PasteAction;
import org.eclipse.emf.edit.ui.action.RedoAction;
import org.eclipse.emf.edit.ui.action.UndoAction;

import org.eclipse.jface.action.IAction;
import org.eclipse.jface.action.IMenuManager;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.action.Separator;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.ISelectionChangedListener;
import org.eclipse.jface.viewers.ISelectionProvider;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.SelectionChangedEvent;

/**
 * A workbench-free adaptation of EMF's generated {@code EditingDomainActionBarContributor} pattern (see
 * {@code EXTLibraryActionBarContributor} in the sample editor). The generated contributor cannot be reused directly in
 * this non-RCP editor: it extends {@code EditingDomainActionBarContributor implements IEditorActionBarContributor} and
 * is driven by {@code IEditorPart}/{@code IActionBars}/the workbench selection service — none of which a plain SWT view
 * has. But the contributor's <em>inner machinery</em> touches only {@link AdapterFactoryEditingDomain} and JFace, so it
 * ports cleanly here.
 *
 * <p>This group keeps the contributor's structure — on each selection change it re-queries the
 * {@link AdapterFactoryEditingDomain#getNewChildDescriptors(Object, Object) new child/sibling descriptors} and rebuilds
 * one {@link CreateChildAction}/{@link CreateSiblingAction} per descriptor (each of which pulls its label <em>and
 * icon</em> from the element's ItemProvider) — but binds to a {@code TreeViewer}'s {@link ISelectionProvider} and a
 * plain {@link MenuManager} instead of an editor part. The standard {@link CutAction}/{@link CopyAction}/
 * {@link PasteAction}/{@link DeleteAction}/{@link UndoAction}/{@link RedoAction} from {@code org.eclipse.emf.edit.ui}
 * (all constructed with just the {@link AdapterFactoryEditingDomain}) replace the view's former bespoke menu actions.
 *
 * <p>Every action runs its command on the editing domain's command stack — the same stack the Vellum
 * {@code CommandStackChangeRecorder} listens to — so each edit is recorded to the {@code ProjectSpace} pending log and
 * is undoable, exactly like the hand-built commands it replaces. What stays behind in the workbench (and is
 * deliberately omitted) is the retargetable-global-action wiring, the Show-Properties-View action, and
 * LoadResource/Validate/Control (they need a workbench page or a shell).
 */
final class VellumEditingActions implements ISelectionChangedListener {

    private final AdapterFactoryEditingDomain domain;

    private final UndoAction undo;
    private final RedoAction redo;
    private final CutAction cut;
    private final CopyAction copy;
    private final PasteAction paste;
    private final DeleteAction delete;

    // Recomputed on every selection change, mirroring the contributor's generateCreateChild/SiblingActions.
    private List<IAction> createChildActions = List.of();
    private List<IAction> createSiblingActions = List.of();

    VellumEditingActions(AdapterFactoryEditingDomain domain) {
        this.domain = domain;
        this.undo = new UndoAction(domain);
        this.redo = new RedoAction(domain);
        this.cut = new CutAction(domain);
        this.copy = new CopyAction(domain);
        this.paste = new PasteAction(domain);
        // removeAllReferences=true matches the generated contributor's removeAllReferencesOnDelete().
        this.delete = new DeleteAction(domain, true);
    }

    /**
     * Register with the tree's selection provider so Cut/Copy/Paste/Delete enablement tracks the selection and the
     * New Child / New Sibling actions are recomputed — the same role the contributor's selection provider plays.
     */
    void bindTo(ISelectionProvider selectionProvider) {
        selectionProvider.addSelectionChangedListener(cut);
        selectionProvider.addSelectionChangedListener(copy);
        selectionProvider.addSelectionChangedListener(paste);
        selectionProvider.addSelectionChangedListener(delete);
        selectionProvider.addSelectionChangedListener(this);
    }

    @Override
    public void selectionChanged(SelectionChangedEvent event) {
        ISelection selection = event.getSelection();
        Object object = null;
        if (selection instanceof IStructuredSelection structured && structured.size() == 1) {
            object = structured.getFirstElement();
        }
        createChildActions = actionsFor(object == null ? null : domain.getNewChildDescriptors(object, null), selection, true);
        createSiblingActions = actionsFor(object == null ? null : domain.getNewChildDescriptors(null, object), selection, false);
    }

    private List<IAction> actionsFor(Collection<?> descriptors, ISelection selection, boolean child) {
        if (descriptors == null || descriptors.isEmpty()) {
            return List.of();
        }
        List<IAction> actions = new ArrayList<>(descriptors.size());
        for (Object descriptor : descriptors) {
            actions.add(child
                    ? new CreateChildAction(domain, selection, descriptor)
                    : new CreateSiblingAction(domain, selection, descriptor));
        }
        return actions;
    }

    /** Fill a context menu the way {@code EditingDomainActionBarContributor} fills the editor's menus. */
    void fillContextMenu(IMenuManager manager) {
        boolean hasChildren = !createChildActions.isEmpty();
        boolean hasSiblings = !createSiblingActions.isEmpty();
        if (hasChildren) {
            MenuManager submenu = new MenuManager("New Child");
            createChildActions.forEach(submenu::add);
            manager.add(submenu);
        }
        if (hasSiblings) {
            MenuManager submenu = new MenuManager("New Sibling");
            createSiblingActions.forEach(submenu::add);
            manager.add(submenu);
        }
        if (hasChildren || hasSiblings) {
            manager.add(new Separator());
        }
        manager.add(cut);
        manager.add(copy);
        manager.add(paste);
        manager.add(delete);
        manager.add(new Separator());
        manager.add(undo);
        manager.add(redo);
    }

    /** Re-evaluate the command-stack-driven Undo/Redo enablement (the selection actions update themselves). */
    void updateActionBars() {
        undo.update();
        redo.update();
    }

    UndoAction undo() {
        return undo;
    }

    RedoAction redo() {
        return redo;
    }

    /** The {@link CreateChildAction}s for the current selection (each carries an ItemProvider label + icon). */
    List<IAction> createChildActions() {
        return createChildActions;
    }

    /** The {@link CreateSiblingAction}s for the current selection (each carries an ItemProvider label + icon). */
    List<IAction> createSiblingActions() {
        return createSiblingActions;
    }
}
