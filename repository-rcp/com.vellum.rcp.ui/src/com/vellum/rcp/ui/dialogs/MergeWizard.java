package com.vellum.rcp.ui.dialogs;

import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.clientkit.merge.MergeSession;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import java.lang.reflect.InvocationTargetException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jface.wizard.Wizard;

/**
 * The Merge Wizard (M6; drill-down {@code vellum-rcp-merge-wizard.md}): drives an interactive merge over a
 * {@link MergeSession} and, on finish, applies the resolved update through the {@link SyncGateway} —
 * {@code resolveWith(session.prompt())}. Opened by {@code UpdateHandler} when an update returns {@code CONFLICT}, and by {@code SyncHandler} when an optimistic push is refused — the second of those arrived later and this sentence named only the first for a commit.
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
        // TRUE, because performFinish forks the apply through this container — see below. It was false while
        // the apply ran on the display thread, where a monitor would have had nothing to report to.
        setNeedsProgressMonitor(true);
    }

    @Override
    public void addPages() {
        addPage(page);
    }

    /**
     * Applies the resolved merge, <b>off the display thread</b>, through this wizard's own container.
     *
     * <h2>Why the container and not {@code BackgroundWork}</h2>
     * This method used to call {@code sync.resolveWith(session.prompt())} inline, and it was on the
     * display-thread inventory for it: a merge apply is a round trip, and it froze the wizard for its length.
     * The inventory named this fix rather than the usual one — <i>"MergeWizard#performFinish wants JFace's own
     * getContainer().run(true, …), not BackgroundWork"</i> — and the reason is that a wizard already <em>has</em>
     * a progress area and a modal context. Opening {@code BackgroundWork}'s dialog on top of a wizard would be a
     * second modal window reporting on the first one's work, where {@code run(true, false, …)} forks onto a
     * worker and reports in the wizard the user is already looking at.
     *
     * <p>{@code session.prompt()} stays on this thread on purpose: it reads the choices the user made in the
     * page, which is view state, and only its <em>result</em> crosses to the worker. Same division as
     * {@code planShare} and {@code sendShare} in the share path.
     *
     * <p>The container wraps a failure in {@link InvocationTargetException}, so the cause is unwrapped before
     * the message is built — otherwise every merge failure would read "java.lang.reflect.InvocationTargetException"
     * where it used to name what went wrong. {@code BackgroundWork}'s own note records the same hazard with
     * teeth: there, a wrapped exception would have routed offline commits to an error dialog instead of the
     * reconnect queue.
     */
    @Override
    public boolean performFinish() {
        if (!session.isComplete()) {
            page.setErrorMessage("Some conflicts are still unresolved.");
            return false;
        }
        InteractiveMergePolicy.MergeChoicePrompt prompt = session.prompt(); // view state: read here, not on the worker
        UpdateResult[] applied = new UpdateResult[1];
        try {
            getContainer().run(true, false, monitor -> {
                monitor.beginTask("Applying the merge…", IProgressMonitor.UNKNOWN);
                try {
                    applied[0] = sync.resolveWith(prompt);
                } finally {
                    monitor.done();
                }
            });
        } catch (InvocationTargetException failed) {
            Throwable cause = failed.getCause() == null ? failed : failed.getCause();
            page.setErrorMessage("Merge failed: " + cause.getMessage());
            return false;
        } catch (InterruptedException interrupted) {
            // fork=true with cancelable=false: nothing can request a stop, so this is a third party interrupting
            // the worker rather than the user abandoning the merge. Say so instead of claiming either.
            Thread.currentThread().interrupt();
            page.setErrorMessage("Merge was interrupted before it could be applied.");
            return false;
        }
        result = applied[0];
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
