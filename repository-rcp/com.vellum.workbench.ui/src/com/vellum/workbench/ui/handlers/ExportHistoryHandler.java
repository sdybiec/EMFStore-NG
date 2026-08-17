package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.security.SessionId;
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
 * Export project history (spec §13.4; drill-down {@code vellum-rcp-model-repositories-vs-emfstore.md} §9.5): writes the
 * selected remote project's full version graph to a {@code .vellumhistory} bundle on disk — for backup/migration or
 * seeding another server. ADMINISTER-gated, and the export runs on the project's <b>owning</b> server session (P2).
 */
public final class ExportHistoryHandler extends AbstractHandler {

    private static final String EXTENSION = "*.vellumhistory";

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        String projectId = Checkouts.selectedProjectId(event);
        RepositorySession session = Checkouts.sessionFor(event);
        if (projectId == null || session == null) {
            return null;
        }
        FileDialog dialog = new FileDialog(shell, SWT.SAVE);
        dialog.setText("Export Project History");
        dialog.setFileName(projectId + ".vellumhistory");
        dialog.setFilterExtensions(new String[] {EXTENSION, "*.*"});
        dialog.setOverwrite(true);
        String target = dialog.open();
        if (target == null) {
            return null;
        }
        try {
            SessionId sessionId = session.connection().session().orElseThrow().session();
            byte[] bundle = session.repositories().exportHistory(sessionId, projectId);
            Files.write(Path.of(target), bundle);
            MessageDialog.openInformation(shell, "Export Project History",
                    "Exported " + projectId + " (" + bundle.length + " bytes) to\n" + target + ".");
        } catch (Exception failed) {
            MessageDialog.openError(shell, "Export failed",
                    "Could not export the history of '" + projectId + "'.\n\n" + failed.getMessage());
        }
        return null;
    }
}
