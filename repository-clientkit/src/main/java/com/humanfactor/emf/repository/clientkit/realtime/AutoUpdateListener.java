package com.humanfactor.emf.repository.clientkit.realtime;

/**
 * Notified after an {@link AutoUpdater} applies (or attempts) an update in response to a remote commit. UI
 * listeners refresh the affected editors/views and, on a conflict, open the Merge Wizard. Runs on the thread the
 * update ran on; UI listeners marshal onto the UI thread.
 */
@FunctionalInterface
public interface AutoUpdateListener {

    void onAutoUpdate(AutoUpdateEvent event);
}
