package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import java.util.function.Supplier;

/**
 * Wraps the application of an auto-triggered update (drill-down mirror of the SDK's
 * {@code RealtimeSynchronizer.UpdateGuard}). The workbench passes a guard that marshals onto the UI thread and
 * suspends the editor's change recorder around the update, so applying remote changes does not re-record them as
 * local edits. The default runs the update directly (for headless use).
 */
@FunctionalInterface
public interface UpdateGuard {

    UpdateResult applyUpdate(Supplier<UpdateResult> update);

    /** Run the update directly, with no marshaling or recorder suspension. */
    static UpdateGuard direct() {
        return Supplier::get;
    }
}
