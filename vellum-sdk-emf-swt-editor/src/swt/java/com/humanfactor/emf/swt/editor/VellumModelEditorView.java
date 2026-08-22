package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.model.ModelElementId;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.edit.ui.action.RedoAction;
import org.eclipse.emf.edit.ui.action.UndoAction;
import org.eclipse.emf.edit.ui.provider.AdapterFactoryContentProvider;
import org.eclipse.emf.edit.ui.provider.AdapterFactoryLabelProvider;

import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.viewers.DecoratingLabelProvider;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TreeViewer;

import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Menu;

/**
 * The JFace {@link TreeViewer} + property table over a {@link VellumEmfEditingSession} — the SWT half of the editor,
 * compiled only under the {@code swt} profile (see the module pom). It uses {@code org.eclipse.emf.edit.ui} for the
 * tree — ItemProvider labels <em>and icons</em> ({@link AdapterFactoryLabelProvider}) — and its context menu is built by
 * {@link VellumEditingActions}, a workbench-free adaptation of EMF's generated {@code EditingDomainActionBarContributor}
 * (New Child/New Sibling from the ItemProviders, plus the standard Cut/Copy/Paste/Delete/Undo/Redo actions). Every edit
 * flows through the session's command stack, so it is recorded to the Vellum
 * {@link com.humanfactor.emf.repository.client.ProjectSpace} pending log and is undoable.
 *
 * <p><b>Property table (not {@code ExtendedPropertySheetPage}).</b> EMF.Edit's {@code ExtendedPropertySheetPage} is a
 * workbench Properties-view page: its constructor calls {@code PlatformUI.getWorkbench()} for the clipboard's display,
 * so it cannot be built in a non-RCP app (the xvfb smoke test confirms this). The standalone equivalent is
 * {@link VellumPropertySheet}, which this view hosts internally (via {@link #createPropertyTable}) and keeps in sync
 * with its own tree selection; the tabbed {@link VellumShell} instead hosts one shared sheet and retargets it to the
 * active editor.
 *
 * <p>{@code emf.edit.ui} (and its sibling {@code emf.common.ui}) are p2-only; the module mirrors them into the local
 * Maven repo — see the {@code swt} profile note. Selection is reported as a {@link ModelElementId} for per-element
 * presence (feature 3).
 */
public final class VellumModelEditorView {

    private final VellumEmfEditingSession session;
    private final VellumPropertySheet sheet = new VellumPropertySheet();

    private TreeViewer viewer;
    private VellumEditingActions editingActions;
    private Consumer<ModelElementId> onElementSelected = id -> { };
    private PresenceLabelDecorator presenceDecorator; // null until enablePresenceDecoration is called

    public VellumModelEditorView(VellumEmfEditingSession session) {
        this.session = session;
    }

    /** Build the model tree in {@code parent}, rooted at the whole {@code XMIResource} (all of the project's models). */
    public Control createTree(Composite parent) {
        return createTree(parent, session.resource());
    }

    /**
     * Build the model tree in {@code parent} rooted at {@code input}: the {@code XMIResource} (all models in the
     * project) or a {@link ModelInput} wrapping a single model's root {@link EObject} — a per-model editor tab passes
     * the latter so it shows only that model. A {@link RootInputContentProvider} makes the wrapped root appear as the
     * single top-level node (its own children below), while a resource input still yields its contents.
     */
    public Control createTree(Composite parent, Object input) {
        viewer = new TreeViewer(parent, SWT.MULTI | SWT.H_SCROLL | SWT.V_SCROLL);
        viewer.setContentProvider(new RootInputContentProvider(session.adapterFactory()));
        viewer.setLabelProvider(new AdapterFactoryLabelProvider(session.adapterFactory())); // labels + icons
        viewer.setUseHashlookup(true);
        viewer.setInput(input);

        // The EMF.Edit editing actions (New Child/Sibling, Cut/Copy/Paste/Delete, Undo/Redo) — the
        // EditingDomainActionBarContributor pattern, de-workbenched. Bound to the tree so their state tracks selection.
        editingActions = new VellumEditingActions(session.editingDomain());
        editingActions.bindTo(viewer);

        // Repaint (and refresh action/property state) on any model change — local edits and applied remote updates.
        session.space().addChangeListener(this::onModelChangedAsync);

        // Per-element presence (feature 3) + keep the property table in sync with the tree selection.
        viewer.addSelectionChangedListener(event -> {
            IStructuredSelection selection = (IStructuredSelection) event.getSelection();
            setPropertyInput(selection.getFirstElement() instanceof EObject e ? e : null);
            ModelElementId id = selectedElementId(selection);
            if (id != null) {
                onElementSelected.accept(id);
            }
        });

        installContextMenu();
        return viewer.getControl();
    }

    /**
     * Build the property table (with an editable value cell editor) in {@code parent} — place it beside
     * {@link #createTree} in a {@code SashForm}. Rows are the selected element's {@link IItemPropertyDescriptor}s from
     * the ItemProviders; editing a value runs a {@link SetCommand} on the command stack, so it is recorded and undoable.
     */
    public Control createPropertyTable(Composite parent) {
        sheet.setSource(session.adapterFactory(), session.editingDomain());
        return sheet.createControl(parent);
    }

    /** Show {@code object}'s properties in the property table (or clear it for a null/non-element selection). */
    public void setPropertyInput(EObject object) {
        sheet.setInput(object);
    }

    public TableViewer propertyTable() {
        return sheet.table();
    }

    public TreeViewer viewer() {
        return viewer;
    }

    public UndoAction undoAction() {
        return editingActions.undo();
    }

    public RedoAction redoAction() {
        return editingActions.redo();
    }

    /** The EMF.Edit editing-action group backing the context menu (New Child/Sibling, Cut/Copy/Paste/Delete, Undo/Redo). */
    VellumEditingActions editingActions() {
        return editingActions;
    }

    /** Register a per-element presence sink; called with the selected element's id on every selection change. */
    public void onElementSelected(Consumer<ModelElementId> sink) {
        this.onElementSelected = sink == null ? id -> { } : sink;
    }

    /**
     * Overlay an "also here" presence decoration on the tree (feature 3): {@code peersOf} maps a tree element to the
     * other users present on it, and each element carrying peers gets a suffix. Wraps the ItemProvider label provider
     * in a {@link DecoratingLabelProvider} (a fresh {@link AdapterFactoryLabelProvider} so the previously-set bare one
     * is disposed cleanly), keeping the element's own label and icon. Call {@link #refreshPresenceDecoration()} to
     * repaint when presence moves.
     */
    public void enablePresenceDecoration(Function<Object, List<String>> peersOf) {
        if (viewer == null || viewer.getControl().isDisposed()) {
            return;
        }
        presenceDecorator = new PresenceLabelDecorator(peersOf);
        viewer.setLabelProvider(new DecoratingLabelProvider(
                new AdapterFactoryLabelProvider(session.adapterFactory()), presenceDecorator));
    }

    /** Repaint the "also here" decoration (a peer entered, moved, or left); no-op if presence is not enabled. */
    public void refreshPresenceDecoration() {
        if (presenceDecorator != null && viewer != null && !viewer.getControl().isDisposed()) {
            presenceDecorator.changed();
        }
    }

    /** Refresh the tree + property table and re-evaluate undo/redo enablement on the UI thread. */
    public void refresh() {
        if (viewer != null && !viewer.getControl().isDisposed()) {
            viewer.refresh();
            if (editingActions != null) {
                editingActions.updateActionBars();
            }
        }
        sheet.refresh();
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

    private void installContextMenu() {
        MenuManager menuManager = new MenuManager("#PopupMenu");
        menuManager.setRemoveAllWhenShown(true); // rebuild per popup, so the dynamic New Child/Sibling menus stay current
        menuManager.addMenuListener(editingActions::fillContextMenu);
        Menu menu = menuManager.createContextMenu(viewer.getControl());
        viewer.getControl().setMenu(menu);
    }

    /**
     * An {@link AdapterFactoryContentProvider} whose top level is the input itself when the input is a single model's
     * root {@link EObject} — so a per-model editor tab shows that model as the tree root (its children below). A
     * {@code Resource} input keeps the default behavior (its contents are the top level), so the whole-project variant
     * is unchanged.
     */
    /**
     * A per-model tab's tree input: a thin wrapper around the model's root {@link EObject}. It is deliberately
     * <em>distinct</em> from the root object itself — if the bare EObject were both the viewer input <em>and</em> its
     * single top-level element, JFace would treat that element as the invisible tree root and refuse to select it,
     * leaving the shared property sheet empty when a tab first selects its model. Passing a wrapper as the input makes
     * the root EObject an ordinary, selectable top-level node.
     */
    public record ModelInput(EObject root) { }

    /**
     * An {@link AdapterFactoryContentProvider} whose top level is a single model's root {@link EObject} when the input
     * is a {@link ModelInput} (a per-model editor tab), and the resource's contents otherwise (the whole-project
     * variant, unchanged). The root element reports no parent, so {@code TreeViewer.setSelection(root)} locates it
     * rather than chasing the ItemProvider's {@code Resource} parent, which is not a node in this tree.
     */
    private static final class RootInputContentProvider extends AdapterFactoryContentProvider {
        private EObject rootElement;

        RootInputContentProvider(org.eclipse.emf.edit.provider.ComposedAdapterFactory adapterFactory) {
            super(adapterFactory);
        }

        @Override
        public void inputChanged(org.eclipse.jface.viewers.Viewer viewer, Object oldInput, Object newInput) {
            this.rootElement = newInput instanceof ModelInput model ? model.root() : null;
            super.inputChanged(viewer, oldInput, newInput);
        }

        @Override
        public Object[] getElements(Object object) {
            if (object instanceof ModelInput model) {
                return new Object[] {model.root()};
            }
            return super.getElements(object); // a Resource input keeps its contents as the top level
        }

        @Override
        public Object getParent(Object object) {
            return object == rootElement ? null : super.getParent(object);
        }
    }
}
