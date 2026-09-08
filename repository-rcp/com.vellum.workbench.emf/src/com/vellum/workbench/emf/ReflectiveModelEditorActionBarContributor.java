package com.vellum.workbench.emf;

import com.vellum.emf.ui.VellumUndoAction;

import java.util.ArrayList;
import java.util.Collection;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.domain.IEditingDomainProvider;
import org.eclipse.emf.edit.ui.action.CreateChildAction;
import org.eclipse.emf.edit.ui.action.CreateSiblingAction;
import org.eclipse.emf.edit.ui.action.EditingDomainActionBarContributor;
import org.eclipse.emf.edit.ui.action.UndoAction;
import org.eclipse.jface.action.ActionContributionItem;
import org.eclipse.jface.action.IAction;
import org.eclipse.jface.action.IContributionItem;
import org.eclipse.jface.action.IContributionManager;
import org.eclipse.jface.action.IMenuManager;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.action.SubContributionItem;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.ISelectionChangedListener;
import org.eclipse.jface.viewers.ISelectionProvider;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.SelectionChangedEvent;
import org.eclipse.ui.IEditorPart;

/**
 * Editor action-bar contributor for the {@link ReflectiveModelEditor} (M2; drill-down
 * {@code vellum-rcp-emf-onboarding.md} §5). Extends EMF.Edit's {@link EditingDomainActionBarContributor}, which wires
 * the workbench's global edit actions — Undo, Redo, Cut, Copy, Paste, Delete, Select All — to the active editor's
 * {@link EditingDomain} command stack, and adds the model-shaping <em>New Child</em> and <em>New Sibling</em>
 * submenus. Both the sub-menus and the retargeted edit actions execute EMF commands on that command stack, so every
 * change flows through the editor's change recorder into the versioned pending change set (Commit, M5) — exactly like
 * any other model edit.
 *
 * <p>The create actions are regenerated from the current selection's {@code getNewChildDescriptors} whenever the
 * selection changes, so the menus always offer the children/siblings legal for the selected element. Registered on
 * the editor via {@code contributorClass} in {@code plugin.xml}; the editor itself owns the tree context menu and
 * delegates its population back here through {@link #menuAboutToShow}.
 */
public class ReflectiveModelEditorActionBarContributor extends EditingDomainActionBarContributor
        implements ISelectionChangedListener {

    private IEditorPart activeEditor;
    private ISelectionProvider selectionProvider;

    private Collection<IAction> createChildActions;
    private IMenuManager createChildMenu;
    private Collection<IAction> createSiblingActions;
    private IMenuManager createSiblingMenu;

    public ReflectiveModelEditorActionBarContributor() {
        super(ADDITIONS_LAST_STYLE); // place our submenus after the standard edit group
    }

    /**
     * The Undo action, replaced so its label says which of three things the undo will do.
     *
     * <p>{@code createUndoAction} is EMF's hook for exactly this, and overriding it reaches the workbench's global
     * Edit &gt; Undo too: {@code EditingDomainActionBarContributor} retargets {@code ActionFactory.UNDO} to
     * whatever this returns, so the menu item, the keybinding and any toolbar contribution all get the qualified
     * label without a second wiring. See {@link VellumUndoAction} for what the three outcomes are and why the
     * label could not be right before the command stack became mandatory.
     */
    @Override
    protected UndoAction createUndoAction() {
        return new VellumUndoAction();
    }

    @Override
    public void contributeToMenu(IMenuManager menuManager) {
        super.contributeToMenu(menuManager);
        IMenuManager submenu = new MenuManager("&Model", "com.vellum.workbench.emf.modelMenuID");
        menuManager.insertAfter("additions", submenu);
        createChildMenu = new MenuManager("New &Child");
        submenu.add(createChildMenu);
        createSiblingMenu = new MenuManager("New &Sibling");
        submenu.add(createSiblingMenu);
    }

    @Override
    public void setActiveEditor(IEditorPart part) {
        // A read-only historical editor (History Browser §9) exposes no EditingDomain — getEditingDomain() is null.
        // EMF's inherited global edit actions (Delete/Cut/Copy/Paste) build commands against the active editor's domain
        // (RemoveCommand.create(domain, …)) and would throw an NPE the moment such an editor is activated or its
        // selection changes. There is nothing to edit in a point-in-time snapshot, so present it to the superclass as
        // "no active editable editor": those actions deactivate cleanly. We still track the real part below so the
        // Properties view and the (correctly empty) New Child / New Sibling menus follow the historical selection.
        boolean editable = part instanceof IEditingDomainProvider provider && provider.getEditingDomain() != null;
        super.setActiveEditor(editable ? part : null);
        activeEditor = part;
        if (selectionProvider != null) {
            selectionProvider.removeSelectionChangedListener(this);
        }
        if (part == null) {
            selectionProvider = null;
        } else {
            selectionProvider = part.getSite().getSelectionProvider();
            selectionProvider.addSelectionChangedListener(this);
            selectionChanged(new SelectionChangedEvent(selectionProvider, selectionProvider.getSelection()));
        }
    }

    /** Regenerate the New Child / New Sibling actions for the newly selected element. */
    @Override
    public void selectionChanged(SelectionChangedEvent event) {
        depopulate(createChildMenu, createChildActions);
        depopulate(createSiblingMenu, createSiblingActions);

        Collection<?> childDescriptors = null;
        Collection<?> siblingDescriptors = null;
        ISelection selection = event.getSelection();
        if (selection instanceof IStructuredSelection structured && structured.size() == 1
                && activeEditor instanceof IEditingDomainProvider provider) {
            Object element = structured.getFirstElement();
            EditingDomain domain = provider.getEditingDomain();
            if (domain != null) {
                childDescriptors = domain.getNewChildDescriptors(element, null);
                siblingDescriptors = domain.getNewChildDescriptors(null, element);
            }
        }
        createChildActions = createChildActions(childDescriptors, selection, false);
        createSiblingActions = createChildActions(siblingDescriptors, selection, true);

        populate(createChildMenu, createChildActions);
        populate(createSiblingMenu, createSiblingActions);
    }

    /** Populate the tree's context menu (the editor delegates its {@code menuAboutToShow} here). */
    @Override
    public void menuAboutToShow(IMenuManager menuManager) {
        super.menuAboutToShow(menuManager);
        MenuManager child = new MenuManager("New &Child");
        populate(child, createChildActions);
        menuManager.insertBefore("edit", child);
        MenuManager sibling = new MenuManager("New &Sibling");
        populate(sibling, createSiblingActions);
        menuManager.insertBefore("edit", sibling);
    }

    private Collection<IAction> createChildActions(Collection<?> descriptors, ISelection selection, boolean sibling) {
        Collection<IAction> actions = new ArrayList<>();
        if (descriptors != null) {
            for (Object descriptor : descriptors) {
                actions.add(sibling ? new CreateSiblingAction(activeEditor, selection, descriptor)
                        : new CreateChildAction(activeEditor, selection, descriptor));
            }
        }
        return actions;
    }

    private static void populate(IContributionManager manager, Collection<? extends IAction> actions) {
        if (manager != null && actions != null) {
            for (IAction action : actions) {
                manager.add(action);
            }
        }
    }

    private static void depopulate(IContributionManager manager, Collection<? extends IAction> actions) {
        if (manager == null || actions == null) {
            return;
        }
        for (IContributionItem item : manager.getItems()) {
            IContributionItem inner = item;
            while (inner instanceof SubContributionItem sub) {
                inner = sub.getInnerItem();
            }
            if (inner instanceof ActionContributionItem aci && actions.contains(aci.getAction())) {
                manager.remove(item);
            }
        }
    }
}
