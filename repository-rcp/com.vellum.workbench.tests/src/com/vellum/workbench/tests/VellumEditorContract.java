package com.vellum.workbench.tests;

import com.humanfactor.emf.repository.clientkit.emf.VellumCommandStack;
import com.humanfactor.emf.repository.clientkit.emf.VellumReflectiveItemProviderAdapterFactory;
import com.vellum.emf.ui.VellumUndoAction;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.common.command.Command;
import org.eclipse.emf.common.ui.viewer.IViewerProvider;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.domain.IEditingDomainProvider;
import org.eclipse.emf.edit.provider.IItemLabelProvider;
import org.eclipse.emf.edit.provider.ItemProviderAdapter;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.actions.ActionFactory;

/**
 * <b>What it takes for a generated EMF editor to edit a Vellum model</b>, as checks any editor can be run against.
 * On the UI thread, against an editor open and active on a {@code vellum:} model, opened <em>directly</em> rather than
 * through {@code ModelEditorOpener}, so the opener's outside help (marking the stack saved after every command) does
 * not answer for the editor. {@code vellum-aware-generated-editor.md} phase 1.
 *
 * <ol>
 *   <li>The command stack is a {@link VellumCommandStack}: a plain one cannot say when a user action begins or
 *       ends, and the workbench refuses it.</li>
 *   <li>An object of a type with no generated item provider is served by
 *       {@link VellumReflectiveItemProviderAdapterFactory}: EMF's own reflective factory crashes on its feature-map
 *       rows.</li>
 *   <li>Undo is a {@link VellumUndoAction}, which says which of its three outcomes it will have.</li>
 *   <li>After an edit the editor is not dirty: edits are recorded as they are made, and a save prompt would mislead.</li>
 *   <li>Save As is not allowed: it would re-point the project's live model at a file.</li>
 *   <li>It offers its tree ({@link IViewerProvider}), which presence decorates.</li>
 * </ol>
 */
final class VellumEditorContract {

    private VellumEditorContract() {
    }

    /** The items {@code editor} breaks, each named; empty when it keeps them all. Makes one edit to its model. */
    static List<String> violations(IEditorPart editor) {
        List<String> broken = new ArrayList<>();
        if (!(editor instanceof IEditingDomainProvider provider) || provider.getEditingDomain() == null) {
            broken.add("0: it offers no editing domain");
            return broken;
        }
        EditingDomain domain = provider.getEditingDomain();
        if (!(domain.getCommandStack() instanceof VellumCommandStack)) {
            broken.add("1: its command stack is " + domain.getCommandStack().getClass().getName()
                    + ", not a VellumCommandStack");
        }
        if (!(domain instanceof AdapterFactoryEditingDomain afd)
                || !(afd.getAdapterFactory().adapt(anObjectWithNoGeneratedProvider(), IItemLabelProvider.class)
                        instanceof ItemProviderAdapter adapter)
                || !(adapter.getAdapterFactory() instanceof VellumReflectiveItemProviderAdapterFactory)) {
            broken.add("2: a type with no generated item provider is not served by "
                    + "VellumReflectiveItemProviderAdapterFactory");
        }
        Object undo = editor.getEditorSite().getActionBars().getGlobalActionHandler(ActionFactory.UNDO.getId());
        if (!(undo instanceof VellumUndoAction)) {
            broken.add("3: Undo is " + (undo == null ? "absent" : undo.getClass().getName()) + ", not a VellumUndoAction");
        }
        EObject root = firstRoot(domain);
        if (root == null) {
            broken.add("4: there is no model to edit");
        } else {
            EAttribute name = (EAttribute) root.eClass().getEAllAttributes().stream()
                    .filter(attribute -> attribute.getEType() == EcorePackage.Literals.ESTRING
                            && !attribute.isMany() && attribute.isChangeable())
                    .findFirst().orElse(null);
            if (name == null) {
                broken.add("4: the model's root has no string attribute to edit");
            } else {
                Command edit = SetCommand.create(domain, root, name, "edited by the contract");
                domain.getCommandStack().execute(edit);
                if (editor.isDirty()) {
                    broken.add("4: it is dirty after an edit, so it would prompt to save what is already recorded");
                }
            }
        }
        if (editor.isSaveAsAllowed()) {
            broken.add("5: it allows Save As, which would re-point the live model at a file");
        }
        if (!(editor instanceof IViewerProvider viewers) || viewers.getViewer() == null) {
            broken.add("6: it does not offer its tree through IViewerProvider");
        }
        return broken;
    }

    private static EObject firstRoot(EditingDomain domain) {
        for (Resource resource : domain.getResourceSet().getResources()) {
            if (!resource.getContents().isEmpty()) {
                return resource.getContents().get(0);
            }
        }
        return null;
    }

    /** An object of a dynamic class in a package nothing has generated providers for. */
    private static EObject anObjectWithNoGeneratedProvider() {
        EcoreFactory ecore = EcoreFactory.eINSTANCE;
        EPackage pkg = ecore.createEPackage();
        pkg.setName("contract");
        pkg.setNsPrefix("contract");
        pkg.setNsURI("http://example.org/vellum-editor-contract");
        EClass gadget = ecore.createEClass();
        gadget.setName("Gadget");
        EList<org.eclipse.emf.ecore.EClassifier> classifiers = pkg.getEClassifiers();
        classifiers.add(gadget);
        return EcoreUtil.create(gadget);
    }
}
