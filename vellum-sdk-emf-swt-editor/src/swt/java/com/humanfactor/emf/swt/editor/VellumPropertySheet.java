package com.humanfactor.emf.swt.editor;

import java.util.List;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;
import org.eclipse.emf.edit.provider.IItemPropertyDescriptor;
import org.eclipse.emf.edit.provider.IItemPropertySource;

import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.CellEditor;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.EditingSupport;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.jface.viewers.TextCellEditor;

import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;

/**
 * A standalone EMF.Edit property sheet — a JFace {@link TableViewer} over an element's ItemProvider
 * {@link IItemPropertyDescriptor}s, with an editable Value column ({@link TextCellEditor}) that writes back through a
 * {@link SetCommand} on the editing domain's command stack (so a property edit is recorded to the Vellum
 * {@code ProjectSpace} and is undoable, like any other edit).
 *
 * <p>Extracted from {@link VellumModelEditorView} so it can be hosted two ways: <b>per-editor</b> (the single-editor
 * shell, where the view owns one internally), or <b>once and shared</b>, {@link #setSource retargeted} to the active
 * editor on every tab switch (the tabbed multi-editor {@link VellumShell}). That retargeting is the point of the
 * split: the descriptors and the write-back command both depend on <em>which</em> editor's adapter factory / editing
 * domain is active, so the sheet must be told its source, not bound to one editor for life.
 */
public final class VellumPropertySheet {

    private TableViewer table;
    private ComposedAdapterFactory adapterFactory;
    private AdapterFactoryEditingDomain domain;
    private EObject input;

    /** Build the Property/Value table in {@code parent}. */
    public Control createControl(Composite parent) {
        table = new TableViewer(parent, SWT.FULL_SELECTION | SWT.BORDER);
        table.getTable().setHeaderVisible(true);
        table.setContentProvider(ArrayContentProvider.getInstance());

        TableViewerColumn nameColumn = new TableViewerColumn(table, SWT.NONE);
        nameColumn.getColumn().setText("Property");
        nameColumn.getColumn().setWidth(160);
        nameColumn.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                return ((IItemPropertyDescriptor) element).getDisplayName(input);
            }
        });

        TableViewerColumn valueColumn = new TableViewerColumn(table, SWT.NONE);
        valueColumn.getColumn().setText("Value");
        valueColumn.getColumn().setWidth(220);
        valueColumn.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                IItemPropertyDescriptor pd = (IItemPropertyDescriptor) element;
                Object value = pd.getPropertyValue(input);
                return value == null ? "" : pd.getLabelProvider(input).getText(value);
            }
        });
        valueColumn.setEditingSupport(new ValueEditingSupport(table));

        return table.getControl();
    }

    /** Point the sheet at an editor's adapter factory + editing domain — call whenever the active editor changes. */
    public void setSource(ComposedAdapterFactory adapterFactory, AdapterFactoryEditingDomain domain) {
        this.adapterFactory = adapterFactory;
        this.domain = domain;
    }

    /** Show {@code object}'s properties (or clear the table for a null/non-element selection). */
    public void setInput(EObject object) {
        this.input = object;
        if (table == null || table.getControl().isDisposed()) {
            return;
        }
        IItemPropertySource source = (object == null || adapterFactory == null) ? null
                : (IItemPropertySource) adapterFactory.adapt(object, IItemPropertySource.class);
        table.setInput(source == null ? List.of() : source.getPropertyDescriptors(object));
    }

    public void refresh() {
        if (table != null && !table.getControl().isDisposed()) {
            table.refresh();
        }
    }

    public TableViewer table() {
        return table;
    }

    /** Edits a single-valued {@link EAttribute} via a {@link SetCommand} on the active domain's command stack. */
    private final class ValueEditingSupport extends EditingSupport {

        private final TextCellEditor cellEditor;

        ValueEditingSupport(TableViewer table) {
            super(table);
            this.cellEditor = new TextCellEditor(table.getTable());
        }

        @Override
        protected CellEditor getCellEditor(Object element) {
            return cellEditor;
        }

        @Override
        protected boolean canEdit(Object element) {
            IItemPropertyDescriptor pd = (IItemPropertyDescriptor) element;
            return input != null && domain != null
                    && pd.canSetProperty(input)
                    && pd.getFeature(input) instanceof EAttribute;
        }

        @Override
        protected Object getValue(Object element) {
            IItemPropertyDescriptor pd = (IItemPropertyDescriptor) element;
            Object value = pd.getPropertyValue(input);
            return value == null ? "" : pd.getLabelProvider(input).getText(value);
        }

        @Override
        protected void setValue(Object element, Object value) {
            IItemPropertyDescriptor pd = (IItemPropertyDescriptor) element;
            if (!(pd.getFeature(input) instanceof EAttribute attribute)) {
                return;
            }
            Object coerced = EcoreUtil.createFromString(attribute.getEAttributeType(), String.valueOf(value));
            domain.getCommandStack().execute(SetCommand.create(domain, input, attribute, coerced));
            refresh();
        }
    }
}
