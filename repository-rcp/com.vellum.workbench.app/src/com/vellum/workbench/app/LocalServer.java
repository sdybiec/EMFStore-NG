package com.vellum.workbench.app;

import com.humanfactor.emf.repository.clientkit.server.LocalServerController;
import com.humanfactor.emf.repository.clientkit.server.ServerState;

/**
 * Holds the workbench's single bundled Local Vellum controller (M3) so the Start / Stop actions and the shutdown
 * hook share one lifecycle. The controller itself is the kit's headless-tested {@link LocalServerController}; this
 * is only the app-level singleton that owns it while it runs.
 */
public final class LocalServer {

    private static volatile LocalServerController controller;

    private LocalServer() {
    }

    static void set(LocalServerController running) {
        controller = running;
    }

    static boolean isRunning() {
        LocalServerController current = controller;
        return current != null && current.state() == ServerState.RUNNING;
    }

    /** Stops the local server if one is running (idempotent); called by the Stop action and at shutdown. */
    static void stopIfRunning() {
        LocalServerController current = controller;
        if (current != null) {
            current.stop();
            controller = null;
        }
    }
}
