package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.emf.EmfMetamodels;
import com.humanfactor.emf.repository.clientkit.emf.PortableHistoryBundle;
import com.humanfactor.emf.repository.security.SessionId;
import com.vellum.workbench.ui.actions.Checkouts;
import com.vellum.workbench.ui.session.RepositorySession;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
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
 */
public final class ExportHistoryHandler extends AbstractHandler {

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
        dialog.setFilterExtensions(new String[] {"*.vellumhistory", "*.*"});
        dialog.setOverwrite(true);
        String target = dialog.open();
        if (target == null) {
            return null;
        }
        try {
            SessionId sessionId = session.connection().session().orElseThrow().session();
            byte[] history = session.repositories().exportHistory(sessionId, projectId);

            // Bundle the project's metamodel when the workbench has it, so the export is self-contained.
            Map<String, byte[]> metamodels = metamodelsFor(session, projectId);
            byte[] fileBytes = metamodels.isEmpty() ? history : PortableHistoryBundle.pack(history, metamodels);
            Files.write(Path.of(target), fileBytes);

            String withMetamodel = metamodels.isEmpty()
                    ? "\n\nThe metamodel was not bundled (not available in this workbench); the target must already "
                            + "have it."
                    : "\n\nIts metamodel is bundled, so it can be imported on a workbench that does not have it.";
            MessageDialog.openInformation(shell, "Export Project History",
                    "Exported " + projectId + " (" + fileBytes.length + " bytes) to\n" + target + "." + withMetamodel);
        } catch (Exception failed) {
            MessageDialog.openError(shell, "Export failed",
                    "Could not export the history of '" + projectId + "'.\n\n" + failed.getMessage());
        }
        return null;
    }

    /** The project's metamodel as {@code .ecore} blobs (by nsURI), or empty when the workbench cannot resolve it. */
    private static Map<String, byte[]> metamodelsFor(RepositorySession session, String projectId) {
        try {
            String nsUri = session.client().metamodelOf(projectId);
            if (nsUri == null || nsUri.isBlank()) {
                return Map.of();
            }
            return WorkbenchMetamodels.registry().resolve(nsUri).map(EmfMetamodels::toEcore).orElse(Map.of());
        } catch (RuntimeException unavailable) {
            return Map.of(); // fall back to a metamodel-less (id-only) export
        }
    }
}
