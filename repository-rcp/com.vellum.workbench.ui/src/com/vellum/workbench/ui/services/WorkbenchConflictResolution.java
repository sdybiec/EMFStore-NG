package com.vellum.workbench.ui.services;

import com.humanfactor.emf.repository.clientkit.realtime.ConflictResolution;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.vellum.workbench.ui.logging.PlatformLog;
import java.lang.reflect.InvocationTargetException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.PlatformUI;

/**
 * The workbench binding of the SDK's {@link ConflictResolution} seam: it applies a project's policy through the RCP
 * {@link ConflictPolicyService} (which owns the per-project {@code ConflictPolicy} store, the feature joins, and the
 * merge audit trail). Shared by the realtime {@code AutoUpdateManager} and the sync {@code OutboxPusher} bindings so
 * both resolve conflicts by exactly the same policy (ADR&nbsp;0011 phase 2).
 *
 * <h2>Two callers, two threads, and why this asks instead of assuming</h2>
 * {@link #resolve} applies a policy by two round trips — {@code PolicyMerge} reads the conflict inbox and then calls
 * {@code resolveWith} — so where it runs matters. The realtime caller reaches it from
 * {@code AutoUpdateManager.react}, which the manager marshals through its {@code UiExecutor}; the workbench binds
 * that to {@link Display#asyncExec} ({@code DisplayUiExecutor}), so <b>that path is the display thread</b> and this
 * was a freeze — the entry {@code WorkbenchConflictResolution#resolve} carried on
 * {@code display-thread-transport-calls.txt}. The sync caller ({@code OutboxPusher}) drains on an injected
 * {@code Executor}, so that path is already a worker.
 *
 * <p>One seam, both callers, and no way to tell them apart from the signature — so this asks at runtime
 * ({@link Display#getCurrent}) rather than assuming either. Off the display thread the policy is applied directly,
 * with nothing to marshal; on it, the work is forked.
 *
 * <h2>Why a busy cursor and not BackgroundWork's dialog</h2>
 * {@link ConflictResolution#resolve} returns a <b>synchronous boolean</b> that {@code react} uses to decide whether
 * to fall back to the Merge Wizard, so the work cannot simply be handed to a {@code Job} — the answer is needed
 * here. {@code IProgressService.busyCursorWhile} satisfies both: it forks the work and spins an event loop on the
 * display thread, so the workbench keeps painting, and it still returns when the work is done.
 *
 * <p>It is also the only option that keeps an <em>automatic</em> policy quiet. The point of an automatic policy is
 * that a remote commit resolves without asking; {@code BackgroundWork}'s {@code ProgressMonitorDialog} would flash
 * a modal window every time one arrived. {@code busyCursorWhile} shows a cursor and escalates to a progress dialog
 * only when the resolve runs long — the same reasoning, and the same API, that {@code OpenModelHandler} records for
 * opening a model ("a small model opens with no flash, a large one shows progress instead of freezing").
 */
public final class WorkbenchConflictResolution implements ConflictResolution {

    // ADR 0010: OSGi Log Service. An automatic resolve is driven by a remote commit, not a user action, so a
    // failure has no dialog to belong to: it goes to the workspace .log and the conflict stays flagged.
    private static final PlatformLog LOG = PlatformLog.forClass(WorkbenchConflictResolution.class);

    @Override
    public boolean isAutomatic(String projectId) {
        return ConflictPolicyService.get().policyFor(projectId).isAutomatic();
    }

    @Override
    public boolean resolve(String projectId, SyncGateway sync, String fromVersion) {
        if (Display.getCurrent() == null) {
            return applyPolicy(projectId, sync, fromVersion); // already on a worker (the sync drain) — nothing to do
        }
        boolean[] resolved = new boolean[1];
        try {
            PlatformUI.getWorkbench().getProgressService().busyCursorWhile(monitor -> {
                monitor.beginTask("Resolving conflicts in " + projectId + "…", IProgressMonitor.UNKNOWN);
                try {
                    resolved[0] = applyPolicy(projectId, sync, fromVersion);
                } finally {
                    monitor.done();
                }
            });
        } catch (InvocationTargetException failed) {
            // The cause, not the wrapper: otherwise every policy failure reads
            // "java.lang.reflect.InvocationTargetException". BackgroundWork's own note records the same hazard.
            Throwable cause = failed.getCause() == null ? failed : failed.getCause();
            LOG.warn("The conflict policy for " + projectId + " could not be applied; it stays flagged as "
                    + "conflicted: " + cause.getMessage());
            return false; // the seam's own "the policy declined or the merge aborted" — the merge UI opens instead
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            LOG.warn("Applying the conflict policy for " + projectId + " was interrupted; it stays flagged.");
            return false;
        }
        return resolved[0];
    }

    private static boolean applyPolicy(String projectId, SyncGateway sync, String fromVersion) {
        return ConflictPolicyService.get().resolve(sync, projectId, fromVersion).isResolved();
    }
}
