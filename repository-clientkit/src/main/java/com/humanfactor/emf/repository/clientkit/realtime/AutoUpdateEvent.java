package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.event.VersionEvent;

/**
 * Reports the outcome of an auto-update triggered by a remote commit. The workbench listens for this to refresh
 * editors/History/navigator, and to open the Merge Wizard when {@link #isConflict()}.
 *
 * <p>A {@code null} {@link #result()} marks a <em>deferred</em> event (offline-client spec §10.4): the remote commit arrived but the
 * project's {@link UpdateAdmission} declined to apply it right now (the user is mid-edit), so nothing was touched — the
 * {@link AutoUpdater} will re-attempt it when the editing state quiets. {@link #isDeferred()} distinguishes it, and
 * both {@link #isConflict()} and {@link #wasApplied()} are {@code false} for it.
 *
 * @param projectId the project that was auto-updated
 * @param trigger   the remote {@code VersionEvent} that triggered it
 * @param result    the update outcome (UP_TO_DATE / UPDATED / MERGED / CONFLICT), or {@code null} when deferred
 */
public record AutoUpdateEvent(String projectId, VersionEvent trigger, UpdateResult result) {

    /** True when the update was held back by the admission policy — nothing was applied (yet). */
    public boolean isDeferred() {
        return result == null;
    }

    /** True when local pending changes conflicted with the incoming version — hand off to the Merge Wizard. */
    public boolean isConflict() {
        return result != null && result.isConflict();
    }

    /** True when the remote changes were integrated (applied outright or via merge). */
    public boolean wasApplied() {
        return result != null
                && (result.status() == UpdateResult.Status.UPDATED || result.status() == UpdateResult.Status.MERGED);
    }
}
