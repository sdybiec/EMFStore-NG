package com.vellum.workbench.tests.stockstack;

import java.util.HashMap;
import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.examples.extlibrary.presentation.EXTLibraryEditor;

/**
 * The sample's editor with its editing domain rebuilt on a plain {@link BasicCommandStack}, as a stock EMF editor
 * has it: an editor that cannot record a live model, for {@code ARefusedEditorOpensTheReflectiveEditorTest}. Declared
 * in this bundle's {@code plugin.xml} with no content type and no extension, so it is opened only by name.
 */
public final class StockStackEditor extends EXTLibraryEditor {

    @Override
    protected void initializeEditingDomain() {
        super.initializeEditingDomain();
        editingDomain = new AdapterFactoryEditingDomain(adapterFactory, new BasicCommandStack(),
                new HashMap<Resource, Boolean>());
    }
}
