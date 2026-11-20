package com.vellum.workbench.ui.handlers;

import com.vellum.workbench.ui.services.PresenceHints;
import com.vellum.workbench.ui.services.PresenceService;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.merge.MergeSession;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.UpdatePreview;
import com.humanfactor.emf.repository.clientkit.sync.UpdateViewModel;
import com.humanfactor.emf.repository.client.PendingUpdate;
import com.humanfactor.emf.repository.client.progress.ProgressSink;
import com.vellum.rcp.ui.BackgroundWork;
import com.vellum.workbench.ui.actions.BlobActions;
import com.vellum.rcp.ui.MergeActions;
import com.vellum.workbench.ui.actions.OpenedProject;
import com.vellum.rcp.ui.dialogs.MergeWizard;
import com.vellum.workbench.ui.dialogs.UpdateDialog;
import com.vellum.workbench.ui.services.SyncEngineService;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.jface.wizard.WizardDialog;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The Update action (M5; drill-down {@code vellum-rcp-commit-update-dialogs.md}): previews the incoming changes for
 * the selected checked-out project in the {@link UpdateDialog}, and — on confirm — applies them over a per-project
 * {@link ControllerSyncGateway}. A clean update reports its new version; a {@code CONFLICT} opens the
 * {@link MergeWizard} over the conflict inbox (with choose-side file rendering), which applies the resolved merge on
 * finish.
 */
public final class UpdateHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            MessageDialog.openInformation(shell, "Update", "Connect to a server first.");
            return null;
        }
        ProjectSpaceView project = BlobActions.selectedProject(event);
        if (project == null) {
            MessageDialog.openInformation(shell, "Update", "Select a checked-out project in the Model Explorer.");
            return null;
        }
        // A local project is on no server, so there is nothing to update from. The command enablement already gates
        // this (onServerProjectSelected); this guards the direct-invocation path too, with a clear message.
        if (!project.state().isOnServer()) {
            MessageDialog.openInformation(shell, "Update",
                    project.projectId() + " is a local project. Share it to a server before you can update.");
            return null;
        }

        ProjectSpace space;
        SyncGateway sync;
        UpdateViewModel updates;
        UpdatePreview preview;
        try {
            // Off the display thread: open() materializes the model snapshot and preview() is a server round trip.
            // Both are reads — the preview exists precisely so that nothing is touched — so neither is bound by the
            // single-writer contract, and together they are the part of an Update whose cost the user notices.
            OpenedProject opened = OpenedProject.open(shell, session, project);
            space = opened.space();
            sync = opened.sync();
            updates = new UpdateViewModel(sync);
            UpdateViewModel checking = updates;
            preview = BackgroundWork.run(shell, "Checking " + project.projectId() + " for incoming changes…",
                    checking::preview);
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Update failed",
                    "Could not check " + project.projectId() + " for incoming changes.\n\n" + failed.getMessage());
            return null;
        }

        if (preview.isUpToDate()) {
            MessageDialog.openInformation(shell, "Update", project.projectId() + " is already up to date.");
            return null;
        }
        String hint = PresenceService.get().hintFor(project, preview.incoming(), PresenceHints.Direction.INCOMING);
        if (new UpdateDialog(shell, preview, updates.nameResolver(preview), hint).open() != Window.OK) {
            return null;
        }

        UpdateResult result;
        // Marked so an auto-update holds off until this is over: one that ran between this fetch and this apply
        // would move the base under it, and the apply would refuse. See AutoUpdater#whileSyncing.
        SyncEngineService.get().markSyncing(project.projectId());
        try {
            String base = space.baseVersion().value(); // the version this update applies onto (M10 §5 range)
            final UpdateViewModel updating = updates;
            final Display display = shell.getDisplay();
            // Fetch on a worker, apply on the writer loop — the split the client tier now offers.
            //
            // The round trip is the part that varies with the server, the link and the other clients, and it
            // mutates nothing, so it belongs off this thread. The apply mutates the project model, so it must be
            // serialized with editing, which in this workbench means the display thread: it is hopped back with
            // syncExec, INSIDE the modal dialog the fetch opened. That placement is what gives the apply's
            // denominator somewhere to render — the dialog is up, its monitor is live, and the span's size is
            // known by the time the apply begins.
            result = BackgroundWork.reporting(shell, "Updating " + project.projectId() + "…", progress ->
                    WorkbenchSession.tracedVersioned("update", project.projectId(), base, () -> {
                        progress.begin("Fetching incoming changes", ProgressSink.UNKNOWN);
                        PendingUpdate fetched = updating.fetchUpdate();
                        progress.done();
                        // syncExec, not asyncExec: the result is this call's return value, and the exception a
                        // failed apply throws has to come back to the catch below rather than vanish into the
                        // event loop. The display thread is inside the dialog's nested loop and services it.
                        UpdateResult[] applied = new UpdateResult[1];
                        display.syncExec(() -> applied[0] = updating.applyUpdate(fetched, progress));
                        return applied[0];
                    }, r -> r.status().name(), UpdateHandler::landedVersion));
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Update failed",
                    "Could not update " + project.projectId() + ".\n\n" + failed.getMessage());
            return null;
        } finally {
            SyncEngineService.get().clearSyncing(project.projectId());
        }

        switch (result.status()) {
            case UP_TO_DATE -> MessageDialog.openInformation(shell, "Update",
                    project.projectId() + " is already up to date.");
            case UPDATED, MERGED -> {
                SyncEngineService.get().clearConflicted(project.projectId()); // the update (or merge) resolved it
                BlobActions.refreshNavigator(event);
                MessageDialog.openInformation(shell, "Update",
                        "Updated " + project.projectId() + " to " + result.version().value() + ".");
            }
            case CONFLICT -> {
                SyncEngineService.get().markConflicted(project.projectId()); // badge it until the merge is resolved
                // OFF THE DISPLAY THREAD, which this was not. sync.conflicts() reads like an accessor and is a
                // server round trip -- ControllerSyncGateway.conflicts calls previewUpdate() for the incoming
                // span before it can build the unified inbox -- so this froze the workbench after the Update
                // dialog closed and before the wizard appeared. The auto-update path had already been fixed this
                // exact way; see MergeActions for what crosses and why the modal wizard makes it safe.
                MergeSession merge;
                try {
                    merge = MergeActions.readConflicts(shell,
                            "Reading the conflicts in " + project.projectId() + "…", sync, space);
                } catch (RuntimeException unreachable) {
                    // The badge stays: the conflict is real and unresolved, and the user can Update again when
                    // the server is back. Reported rather than returned, unlike the auto-update reaction's
                    // silent false, because this user asked for it.
                    MessageDialog.openError(shell, "Update",
                            "Updated " + project.projectId() + " to a conflict, but the conflicts could not be "
                                    + "read.\n\n" + unreachable.getMessage());
                    BlobActions.refreshNavigator(event);
                    return null;
                }
                boolean resolved = new WizardDialog(shell, new MergeWizard(project.projectId(), merge, sync)).open()
                        == Window.OK;
                if (resolved) {
                    SyncEngineService.get().clearConflicted(project.projectId());
                }
                BlobActions.refreshNavigator(event);
            }
            default -> MessageDialog.openInformation(shell, "Update", "Update finished: " + result.status() + ".");
        }
        return null;
    }

    /** The version an update landed, for the M10 trace range — only when it actually moved the head. */
    private static String landedVersion(UpdateResult result) {
        return switch (result.status()) {
            case UPDATED, MERGED -> result.version().value();
            default -> null;
        };
    }
}
