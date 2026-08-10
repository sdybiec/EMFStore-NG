package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.event.VersionEvent;

/**
 * Reports the outcome of an auto-update triggered by a remote commit. The workbench listens for this to refresh
 * editors/History/navigator, and to open the Merge Wizard when {@link #isConflict()}.
 *
 * @param projectId the project that was auto-updated
 * @param trigger   the remote {@code VersionEvent} that triggered it
 * @param result    the update outcome (UP_TO_DATE / UPDATED / MERGED / CONFLICT)
 */
public record AutoUpdateEvent(String projectId, VersionEvent trigger, UpdateResult result) {

    /** True when local pending changes conflicted with the incoming version — hand off to the Merge Wizard. */
    public boolean isConflict() {
        return result.isConflict();
    }

    /** True when the remote changes were integrated (applied outright or via merge). */
    public boolean wasApplied() {
        return result.status() == UpdateResult.Status.UPDATED || result.status() == UpdateResult.Status.MERGED;
    }
}
