package com.vellum.workbench.ui.dialogs;

import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.clientkit.merge.MergeSession;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.vellum.workbench.ui.handlers.UpdateHandler;
import org.eclipse.jface.wizard.Wizard;

/**
 * The Merge Wizard (M6; drill-down {@code vellum-rcp-merge-wizard.md}): drives an interactive merge over a
 * {@link MergeSession} and, on finish, applies the resolved update through the {@link SyncGateway} —
 * {@code resolveWith(session.prompt())}. Opened by {@link UpdateHandler} when an update returns {@code CONFLICT}.
 * Finish is enabled only once every conflict has a chosen side; if the apply does not land as {@code MERGED} the
 * wizard stays open with the reason.
 */
public final class MergeWizard extends Wizard {

    private final MergeSession session;
    private final SyncGateway sync;
    private final MergeWizardPage page;
    private UpdateResult result;

    public MergeWizard(String projectId, MergeSession session, SyncGateway sync) {
        this.session = session;
        this.sync = sync;
        this.page = new MergeWizardPage(session);
        setWindowTitle("Merge — " + projectId);
        setNeedsProgressMonitor(false);
    }

    @Override
    public void addPages() {
        addPage(page);
    }

    @Override
    public boolean performFinish() {
        if (!session.isComplete()) {
            page.setErrorMessage("Some conflicts are still unresolved.");
            return false;
        }
        try {
            result = sync.resolveWith(session.prompt());
        } catch (RuntimeException failed) {
            page.setErrorMessage("Merge failed: " + failed.getMessage());
            return false;
        }
        if (result.status() == UpdateResult.Status.MERGED) {
            return true;
        }
        page.setErrorMessage("Merge did not apply (" + result.status() + ").");
        return false;
    }

    /** The applied result, or {@code null} if the wizard was cancelled or the merge did not land. */
    public UpdateResult result() {
        return result;
    }
}
