package com.vellum.workbench.emf;

import com.vellum.workbench.ui.actions.Checkouts;
import com.vellum.workbench.ui.session.RepositorySession;
import java.nio.file.Files;
import java.nio.file.Path;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Export project history, <b>self-contained</b> (B(iii); drill-down
 * {@code vellum-rcp-model-repositories-vs-emfstore.md} §9.7): writes the selected remote project's full history to a
 * {@code .vellumhistory} file and, when the workbench has the project's metamodel, bundles the {@code .ecore} alongside
 * it (a {@link PortableHistoryBundle}) so it can be re-imported on a workbench that lacks the metamodel. Lives in the
 * EMF layer because bundling the metamodel needs {@link WorkbenchMetamodels the workbench registry}; the server stays
 * metamodel-agnostic. ADMINISTER-gated, on the project's owning server session (P2).
 *
 * <p>An optional {@value #PARAM_PATH} command parameter supplies the target file directly (for scripted/command-service
 * invocations); when absent, a {@link FileDialog} prompts as usual.
 */
public final class ExportHistoryHandler extends AbstractHandler {

    /** Optional command parameter: the file to write, bypassing the Save dialog. */
    public static final String PARAM_PATH = "com.vellum.workbench.ui.exportHistory.path";

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        String projectId = Checkouts.selectedProjectId(event);
        RepositorySession session = Checkouts.sessionFor(event);
        if (projectId == null || session == null) {
            return null;
        }
        String target = event.getParameter(PARAM_PATH);
        boolean interactive = target == null; // a scripted invocation supplies the path and skips prompts/notifications
        if (interactive) {
            FileDialog dialog = new FileDialog(shell, SWT.SAVE);
            dialog.setText("Export Project History");
            dialog.setFileName(projectId + ".vellumhistory");
            dialog.setFilterExtensions(new String[] {"*.vellumhistory", "*.*"});
            dialog.setOverwrite(true);
            target = dialog.open();
        }
        if (target == null) {
            return null;
        }
        try {
            // Assemble the export (self-contained when the workbench has the project's metamodel) and write it.
            byte[] fileBytes = HistoryPortability.exportBytes(session, projectId);
            Files.write(Path.of(target), fileBytes);

            if (interactive) {
                String withMetamodel = HistoryPortability.isSelfContained(fileBytes)
                        ? "\n\nIts metamodel is bundled, so it can be imported on a workbench that does not have it."
                        : "\n\nThe metamodel was not bundled (not available in this workbench); the target must already "
                                + "have it.";
                MessageDialog.openInformation(shell, "Export Project History", "Exported " + projectId + " ("
                        + fileBytes.length + " bytes) to\n" + target + "." + withMetamodel);
            }
        } catch (Exception failed) {
            if (interactive) {
                MessageDialog.openError(shell, "Export failed",
                        "Could not export the history of '" + projectId + "'.\n\n" + failed.getMessage());
            } else {
                throw new RuntimeException("could not export the history of '" + projectId + "'", failed);
            }
        }
        return null;
    }
}
