package com.vellum.workbench.emf;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.emf.common.util.URI;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Registers a dynamic {@code .ecore} metamodel (M2; drill-down {@code vellum-rcp-emf-onboarding.md} §2): picks an
 * {@code .ecore} file and loads it into the workbench {@link WorkbenchMetamodels#registry()}, so models of that
 * metamodel then open in the reflective editor without the nsURI having to be a generated, globally-registered
 * package. Reports the namespace URIs now registered.
 */
public final class RegisterMetamodelHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        FileDialog picker = new FileDialog(shell, SWT.OPEN);
        picker.setText("Register Metamodel");
        picker.setFilterExtensions(new String[] {"*.ecore", "*.*"});
        String picked = picker.open();
        if (picked == null) {
            return null;
        }
        try {
            WorkbenchMetamodels.registry().load(URI.createFileURI(picked));
            WorkbenchMetamodels.store().add(picked); // remember it so it is re-registered next session
            MessageDialog.openInformation(shell, "Register Metamodel",
                    "Registered metamodels:\n\n" + String.join("\n", WorkbenchMetamodels.registry().registeredNsUris()));
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Register Metamodel",
                    "Could not load " + picked + ".\n\n" + failed.getMessage());
        }
        return null;
    }
}
