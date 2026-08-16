package com.vellum.workbench.emf;

import com.vellum.workbench.ui.logging.PlatformLog;
import java.io.UncheckedIOException;
import java.nio.file.Path;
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
 * {@code .ecore} and loads it into the workbench {@link WorkbenchMetamodels#registry()}, so models of that metamodel
 * open in the reflective editor without the nsURI having to be a generated, globally-registered package. The metamodel
 * is copied into the workspace so it is restored on the next launch; if that copy cannot be written, the metamodel is
 * still registered for this session and a warning is logged (no error dialog). Reports the namespace URIs registered.
 */
public final class RegisterMetamodelHandler extends AbstractHandler {

    private static final PlatformLog LOG = PlatformLog.forClass(RegisterMetamodelHandler.class); // ADR 0010: OSGi Log Service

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

        Path source = Path.of(picked);
        Path toLoad;
        try {
            // Copy the .ecore (and any sibling it references) into the state location for next-session restore.
            toLoad = WorkbenchMetamodels.store().register(source);
        } catch (UncheckedIOException copyFailed) {
            // The metamodel loaded fine but could not be copied into the workspace — register the original for this
            // session only and log it, rather than failing the registration the user asked for.
            LOG.warn("Registered '" + picked + "' for this session only — could not copy it into the workspace: "
                    + copyFailed.getMessage());
            toLoad = source;
        } catch (RuntimeException invalid) {
            MessageDialog.openError(shell, "Register Metamodel",
                    "Could not load " + picked + ".\n\n" + invalid.getMessage());
            return null;
        }

        try {
            WorkbenchMetamodels.registry().load(URI.createFileURI(toLoad.toString()));
            MessageDialog.openInformation(shell, "Register Metamodel",
                    "Registered metamodels:\n\n" + String.join("\n", WorkbenchMetamodels.registry().registeredNsUris()));
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Register Metamodel",
                    "Could not load " + picked + ".\n\n" + failed.getMessage());
        }
        return null;
    }
}
