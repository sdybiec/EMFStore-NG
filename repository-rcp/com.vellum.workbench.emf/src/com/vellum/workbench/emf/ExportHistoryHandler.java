package com.vellum.workbench.emf;

import com.vellum.workbench.ui.actions.BackgroundWork;
import com.vellum.workbench.ui.actions.Checkouts;
import com.vellum.workbench.ui.session.RepositorySession;
import java.io.IOException;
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
 * <p>The optional {@value #PARAM_PATH} command parameter chooses where to write, so the command is scriptable:
 * <ul>
 *   <li><b>absent</b> — a {@link FileDialog} prompts (the interactive menu / default);</li>
 *   <li>{@value #QUICK_PATH} — a <b>quick export</b> to a default location ({@code ~/vellum-exports/<id>.vellumhistory})
 *       with no Save prompt, then a confirmation showing the path (the Quick Export History menu item);</li>
 *   <li>any other value — an explicit file path, written with no dialogs at all (scripted/command-service use).</li>
 * </ul>
 */
public final class ExportHistoryHandler extends AbstractHandler {

    /** Optional command parameter: the file to write, or {@link #QUICK_PATH}; absent means prompt with a Save dialog. */
    public static final String PARAM_PATH = "com.vellum.workbench.ui.exportHistory.path";
    /** {@link #PARAM_PATH} sentinel: export to a default location without prompting (still confirms the path). */
    public static final String QUICK_PATH = "@default";

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        String projectId = Checkouts.selectedProjectId(event);
        RepositorySession session = Checkouts.sessionFor(event);
        if (projectId == null || session == null) {
            return null;
        }
        String param = event.getParameter(PARAM_PATH);
        String target;
        boolean notify; // whether to report the outcome in a dialog (skipped only for a fully scripted explicit path)
        if (param == null) { // interactive: choose the file
            FileDialog dialog = new FileDialog(shell, SWT.SAVE);
            dialog.setText("Export Project History");
            dialog.setFileName(projectId + ".vellumhistory");
            dialog.setFilterExtensions(new String[] {"*.vellumhistory", "*.*"});
            dialog.setOverwrite(true);
            target = dialog.open();
            notify = true;
        } else if (QUICK_PATH.equals(param)) { // quick export to a default location, no prompt but confirm the path
            try {
                target = defaultExportPath(projectId).toString();
            } catch (IOException cannotPrepare) {
                MessageDialog.openError(shell, "Export failed",
                        "Could not prepare the default export location.\n\n" + cannotPrepare.getMessage());
                return null;
            }
            notify = true;
        } else { // scripted: explicit path, no dialogs
            target = param;
            notify = false;
        }
        if (target == null) {
            return null;
        }
        try {
            // Assemble the export (self-contained when the workbench has the project's metamodel) and write it.
            // Off the display thread when a user is watching: assembling an export reads the whole version
            // history from the server. The scripted path keeps it inline, because `notify == false` is this
            // command's contract that it opens no dialogs, and a progress dialog is still a dialog.
            byte[] fileBytes = notify
                    ? BackgroundWork.run(shell, "Exporting the history of " + projectId + "…",
                            () -> HistoryPortability.exportBytes(session, projectId))
                    : HistoryPortability.exportBytes(session, projectId);
            Files.write(Path.of(target), fileBytes);

            if (notify) {
                String withMetamodel = HistoryPortability.isSelfContained(fileBytes)
                        ? "\n\nIts metamodel is bundled, so it can be imported on a workbench that does not have it."
                        : "\n\nThe metamodel was not bundled (not available in this workbench); the target must already "
                                + "have it.";
                MessageDialog.openInformation(shell, "Export Project History", "Exported " + projectId + " ("
                        + fileBytes.length + " bytes) to\n" + target + "." + withMetamodel);
            }
        } catch (Exception failed) {
            if (notify) {
                MessageDialog.openError(shell, "Export failed",
                        "Could not export the history of '" + projectId + "'.\n\n" + failed.getMessage());
            } else {
                throw new RuntimeException("could not export the history of '" + projectId + "'", failed);
            }
        }
        return null;
    }

    /** The default quick-export file for {@code projectId}: {@code ~/vellum-exports/<projectId>.vellumhistory}. */
    static Path defaultExportPath(String projectId) throws IOException {
        Path directory = Path.of(System.getProperty("user.home"), "vellum-exports");
        Files.createDirectories(directory);
        return directory.resolve(projectId + ".vellumhistory");
    }
}
