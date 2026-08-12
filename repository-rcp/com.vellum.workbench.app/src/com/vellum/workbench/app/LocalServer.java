package com.vellum.workbench.app;

import com.humanfactor.emf.repository.clientkit.server.LocalServerController;
import com.humanfactor.emf.repository.clientkit.server.ServerState;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Holds the workbench's single bundled Local Vellum controller (M3) so the Start / Stop actions and shutdown share
 * one lifecycle. The controller itself is the kit's headless-tested {@link LocalServerController}; this is only the
 * app-level singleton that owns it while it runs.
 *
 * <p>Two safeguards live here. A <b>JVM shutdown hook</b>, installed the first time a server is set, is a
 * last-resort backstop that stops the child JVM even when the workbench does not close cleanly (the orderly path is
 * {@code WorkbenchAdvisor.preShutdown} → {@link #stopIfRunning}, which runs first; the hook then no-ops). It fires
 * on a normal JVM exit, {@code System.exit}, Ctrl-C, or SIGTERM — but not on an uncatchable SIGKILL. And a small
 * <b>listener</b> list lets {@link LocalServerSourceProvider} re-evaluate the Start / Stop command enablement when
 * the running state changes.
 */
public final class LocalServer {

    private static volatile LocalServerController controller;
    private static volatile boolean starting;
    private static final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private static boolean shutdownHookInstalled;

    private LocalServer() {
    }

    /** Marks a launch in progress so Start disables the instant it is clicked, before the child JVM is ready. */
    static void markStarting() {
        starting = true;
        fire();
    }

    /** Clears the launch-in-progress flag on a failed start (a successful one clears it via {@link #set}). */
    static void clearStarting() {
        starting = false;
        fire();
    }

    static void set(LocalServerController running) {
        controller = running;
        starting = false;
        installShutdownHook(); // so the child JVM is torn down even on an abrupt (non-preShutdown) exit
        fire();
    }

    static boolean isRunning() {
        LocalServerController current = controller;
        return current != null && current.state() == ServerState.RUNNING;
    }

    /** Running <em>or</em> mid-launch — the state that must disable a second Start. */
    static boolean isBusy() {
        return starting || isRunning();
    }

    /** Stops the local server if one is running (idempotent); called by the Stop action, preShutdown, and the hook. */
    static void stopIfRunning() {
        LocalServerController current = controller;
        if (current != null) {
            current.stop();
            controller = null;
            fire();
        }
    }

    /** Registers a callback fired (on the caller's thread) whenever the running state changes — drives enablement. */
    static void addListener(Runnable listener) {
        listeners.add(listener);
    }

    static void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    private static void fire() {
        for (Runnable listener : listeners) {
            try {
                listener.run();
            } catch (RuntimeException ignored) {
                // a listener (e.g. a disposed source provider during shutdown) must not block server teardown
            }
        }
    }

    private static synchronized void installShutdownHook() {
        if (shutdownHookInstalled) {
            return;
        }
        Runtime.getRuntime().addShutdownHook(new Thread(LocalServer::stopIfRunning, "vellum-local-server-shutdown"));
        shutdownHookInstalled = true;
    }
}
