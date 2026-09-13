package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.merge.MergeSession;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.UpdatePreview;
import com.humanfactor.emf.repository.clientkit.sync.UpdateViewModel;
import com.vellum.workbench.ui.actions.BackgroundWork;
import com.vellum.workbench.ui.actions.BlobActions;
import com.vellum.workbench.ui.dialogs.MergeWizard;
import com.vellum.workbench.ui.dialogs.UpdateDialog;
import com.vellum.workbench.ui.services.SyncEngineService;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.jface.wizard.WizardDialog;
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
            space = BackgroundWork.run(shell, "Opening " + project.projectId() + "…", project::open);
            sync = new ControllerSyncGateway(session.client(), space);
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
        if (new UpdateDialog(shell, preview, updates.nameResolver(preview)).open() != Window.OK) {
            return null;
        }

        UpdateResult result;
        try {
            String base = space.baseVersion().value(); // the version this update applies onto (M10 §5 range)
            // STILL ON THE DISPLAY THREAD, and deliberately. SynchronizationController.update fetches the span and
            // applies it in one call, and the apply mutates the project model — which the single-writer contract
            // says must be serialized with editing on this loop. Moving the pair to a worker thread would race a
            // Model Explorer repaint against a mutating model, which is the rare unreproducible kind of defect.
            //
            // So an Update still blocks for the length of the apply. Separating the fetch from the apply is what
            // removes the rest, and it is a change to the client tier rather than to this handler — see
            // docs/design/client-progress-and-cancellation.md §6.
            result = WorkbenchSession.tracedVersioned("update", project.projectId(), base,
                    updates::update, r -> r.status().name(), UpdateHandler::landedVersion);
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Update failed",
                    "Could not update " + project.projectId() + ".\n\n" + failed.getMessage());
            return null;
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
                com.humanfactor.emf.repository.client.workspace.ConflictInbox inbox = sync.conflicts();
                MergeSession merge = new MergeSession(inbox,
                        com.humanfactor.emf.repository.clientkit.merge.MergeDescriptions.forInbox(space.project(), inbox));
                boolean resolved = new WizardDialog(shell, new MergeWizard(project.projectId(), merge, sync)).open()
                        == org.eclipse.jface.window.Window.OK;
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
