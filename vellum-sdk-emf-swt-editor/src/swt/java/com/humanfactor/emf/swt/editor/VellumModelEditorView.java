package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.model.ModelElementId;

import java.util.function.Consumer;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.provider.IItemPropertyDescriptor;
import org.eclipse.emf.edit.provider.IItemPropertySource;
import org.eclipse.emf.edit.ui.action.RedoAction;
import org.eclipse.emf.edit.ui.action.UndoAction;
import org.eclipse.emf.edit.ui.provider.AdapterFactoryContentProvider;
import org.eclipse.emf.edit.ui.provider.AdapterFactoryLabelProvider;

import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.EditingSupport;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.jface.viewers.TextCellEditor;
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
 * so it cannot be built in a non-RCP app (the xvfb smoke test confirms this). The standalone equivalent here is a JFace
 * {@link TableViewer} over the ItemProviders' {@link IItemPropertySource}/{@link IItemPropertyDescriptor} — the same
 * descriptors {@code ExtendedPropertySheetPage} renders — with an editable value column ({@link TextCellEditor}) that
 * writes back through a {@link SetCommand} on the command stack, so a property edit is recorded and undoable too.
 *
 * <p>{@code emf.edit.ui} (and its sibling {@code emf.common.ui}) are p2-only; the module mirrors them into the local
 * Maven repo — see the {@code swt} profile note. Selection is reported as a {@link ModelElementId} for per-element
 * presence (feature 3).
 */
public final class VellumModelEditorView {

    private final VellumEmfEditingSession session;

    private TreeViewer viewer;
    private TableViewer propertyTable;
    private EObject propertyInput;
    private VellumEditingActions editingActions;
    private Consumer<ModelElementId> onElementSelected = id -> { };

    public VellumModelEditorView(VellumEmfEditingSession session) {
        this.session = session;
    }

    /** Build the model tree in {@code parent}. The tree's root input is the {@code XMIResource}. */
    public Control createTree(Composite parent) {
        viewer = new TreeViewer(parent, SWT.MULTI | SWT.H_SCROLL | SWT.V_SCROLL);
        viewer.setContentProvider(new AdapterFactoryContentProvider(session.adapterFactory()));
        viewer.setLabelProvider(new AdapterFactoryLabelProvider(session.adapterFactory())); // labels + icons
        viewer.setUseHashlookup(true);
        viewer.setInput(session.resource());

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
        propertyTable = new TableViewer(parent, SWT.FULL_SELECTION | SWT.BORDER);
        propertyTable.getTable().setHeaderVisible(true);
        propertyTable.setContentProvider(ArrayContentProvider.getInstance());

        TableViewerColumn nameColumn = new TableViewerColumn(propertyTable, SWT.NONE);
        nameColumn.getColumn().setText("Property");
        nameColumn.getColumn().setWidth(160);
        nameColumn.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                return ((IItemPropertyDescriptor) element).getDisplayName(propertyInput);
            }
        });

        TableViewerColumn valueColumn = new TableViewerColumn(propertyTable, SWT.NONE);
        valueColumn.getColumn().setText("Value");
        valueColumn.getColumn().setWidth(220);
        valueColumn.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                IItemPropertyDescriptor pd = (IItemPropertyDescriptor) element;
                Object value = pd.getPropertyValue(propertyInput);
                return value == null ? "" : pd.getLabelProvider(propertyInput).getText(value);
            }
        });
        valueColumn.setEditingSupport(new ValueEditingSupport(propertyTable));

        return propertyTable.getControl();
    }

    /** Show {@code object}'s properties in the property table (or clear it for a null/non-element selection). */
    public void setPropertyInput(EObject object) {
        this.propertyInput = object;
        if (propertyTable == null || propertyTable.getControl().isDisposed()) {
            return;
        }
        IItemPropertySource source = object == null ? null
                : (IItemPropertySource) session.adapterFactory().adapt(object, IItemPropertySource.class);
        propertyTable.setInput(source == null ? java.util.List.of() : source.getPropertyDescriptors(object));
    }

    public TableViewer propertyTable() {
        return propertyTable;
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

    /** Refresh the tree + property table and re-evaluate undo/redo enablement on the UI thread. */
    public void refresh() {
        if (viewer != null && !viewer.getControl().isDisposed()) {
            viewer.refresh();
            if (editingActions != null) {
                editingActions.updateActionBars();
            }
        }
        if (propertyTable != null && !propertyTable.getControl().isDisposed()) {
            propertyTable.refresh();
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

    private void installContextMenu() {
        MenuManager menuManager = new MenuManager("#PopupMenu");
        menuManager.setRemoveAllWhenShown(true); // rebuild per popup, so the dynamic New Child/Sibling menus stay current
        menuManager.addMenuListener(editingActions::fillContextMenu);
        Menu menu = menuManager.createContextMenu(viewer.getControl());
        viewer.getControl().setMenu(menu);
    }

    /**
     * Edits an attribute's value in the property table's Value column with a {@link TextCellEditor}, writing back
     * through a {@link SetCommand} on the command stack (so the change is recorded and undoable). Only single-valued
     * {@link EAttribute}s are editable here; references and multi-valued features are read-only in this table.
     */
    private final class ValueEditingSupport extends EditingSupport {

        private final TextCellEditor cellEditor;

        ValueEditingSupport(TableViewer table) {
            super(table);
            this.cellEditor = new TextCellEditor(table.getTable());
        }

        @Override
        protected org.eclipse.jface.viewers.CellEditor getCellEditor(Object element) {
            return cellEditor;
        }

        @Override
        protected boolean canEdit(Object element) {
            IItemPropertyDescriptor pd = (IItemPropertyDescriptor) element;
            return propertyInput != null
                    && pd.canSetProperty(propertyInput)
                    && pd.getFeature(propertyInput) instanceof EAttribute;
        }

        @Override
        protected Object getValue(Object element) {
            IItemPropertyDescriptor pd = (IItemPropertyDescriptor) element;
            Object value = pd.getPropertyValue(propertyInput);
            return value == null ? "" : pd.getLabelProvider(propertyInput).getText(value);
        }

        @Override
        protected void setValue(Object element, Object value) {
            IItemPropertyDescriptor pd = (IItemPropertyDescriptor) element;
            if (!(pd.getFeature(propertyInput) instanceof EAttribute attribute)) {
                return;
            }
            Object coerced = EcoreUtil.createFromString(attribute.getEAttributeType(), String.valueOf(value));
            session.commandStack().execute(
                    SetCommand.create(session.editingDomain(), propertyInput, attribute, coerced));
            refresh();
        }
    }
}
