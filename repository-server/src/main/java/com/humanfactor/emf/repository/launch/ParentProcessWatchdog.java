package com.humanfactor.emf.repository.launch;

import java.time.Duration;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/**
 * Makes a launched server exit when the process that launched it goes away — a self-reaping backstop for the bundled
 * Local Vellum the workbench spawns. The workbench normally stops its child on shutdown, but an <em>abrupt</em>
 * workbench death (a hard kill, or an error that skips the orderly close) runs no shutdown hook, leaving the child JVM
 * orphaned. A persistent (H2-file) orphan then keeps the workspace database files locked, which blocks the next build
 * or a fresh start. This watchdog polls the parent's liveness and, once it is gone, runs a supplied action (in
 * practice {@code System.exit}) so the child releases its files and ports on its own.
 *
 * <p>Portable and dependency-free: liveness is a {@link BooleanSupplier} so the trigger logic is unit-testable without
 * real processes, and {@link #forParentPid} builds the production supplier from a {@link ProcessHandle} captured once
 * at startup (so a later PID reuse cannot make a dead parent look alive).
 */
public final class ParentProcessWatchdog {

    private final BooleanSupplier parentAlive;
    private final Duration pollInterval;
    private final Runnable onParentGone;
    private volatile boolean fired;

    public ParentProcessWatchdog(BooleanSupplier parentAlive, Duration pollInterval, Runnable onParentGone) {
        this.parentAlive = parentAlive;
        this.pollInterval = pollInterval;
        this.onParentGone = onParentGone;
    }

    /**
     * A watchdog for the process with {@code parentPid}, or empty when that PID is not resolvable now — meaning the
     * parent is already gone (nothing to watch; the caller should treat that as "exit immediately"). The parent's
     * {@link ProcessHandle} is captured once here so liveness tracks that exact process, not whatever later reuses the
     * PID.
     */
    public static Optional<ParentProcessWatchdog> forParentPid(long parentPid, Duration pollInterval,
                                                               Runnable onParentGone) {
        return ProcessHandle.of(parentPid)
                .map(parent -> new ParentProcessWatchdog(parent::isAlive, pollInterval, onParentGone));
    }

    /** Start polling on a daemon thread; the JVM never stays alive just for the watchdog. */
    public void start() {
        Thread thread = new Thread(this::run, "vellum-parent-watchdog");
        thread.setDaemon(true);
        thread.start();
    }

    private void run() {
        while (parentAlive.getAsBoolean()) {
            try {
                Thread.sleep(pollInterval.toMillis());
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        trigger();
    }

    /**
     * Run one liveness check; if the parent is gone, fire {@code onParentGone} (at most once ever) and return whether
     * this call was the one that fired it. Returns {@code false} while the parent is alive, and {@code false} on a
     * repeat call after it has already fired. Package-private: exercised directly by the tests.
     */
    boolean checkOnce() {
        return !parentAlive.getAsBoolean() && trigger();
    }

    private synchronized boolean trigger() {
        if (fired) {
            return false;
        }
        fired = true;
        onParentGone.run();
        return true;
    }
}
