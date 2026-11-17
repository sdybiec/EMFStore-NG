package com.vellum.workbench.app;

import com.vellum.workbench.ui.WorkspaceLock;
import com.vellum.workbench.ui.logging.PlatformLog;
import java.util.Optional;
import org.eclipse.core.runtime.Platform;
import org.eclipse.equinox.app.IApplication;
import org.eclipse.equinox.app.IApplicationContext;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.osgi.service.datalocation.Location;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.PlatformUI;

/**
 * The RCP entry point (drill-down {@code vellum-rcp-scaffolding-and-shell.md} §4). Creates the display and runs
 * the workbench under {@link WorkbenchAdvisor}, translating a restart request into {@link IApplication#EXIT_RESTART}.
 */
public final class WorkbenchApplication implements IApplication {

    // Logs to the platform .log through the OSGi Log Service (ADR 0010), taken by Import-Package — no Require-Bundle on
    // org.eclipse.core.runtime, whose ILog/Status package is split across Equinox bundles and rejected on the module path.
    private static final PlatformLog LOG = PlatformLog.forClass(WorkbenchApplication.class);

    @Override
    public Object start(IApplicationContext context) {
        installUncaughtExceptionLogger();
        installExitMarker();
        // First thing: warm the AWT font manager off the UI thread. SWT rasterizes SVG icons through JSVG, whose first
        // text layout enumerates every installed font — a multi-second Windows cold-start that would otherwise run on
        // the UI thread during startup and freeze the workbench (see AwtFontPrewarm). Started here so the scan overlaps
        // the rest of the launch and is done before the first SVG icon paints.
        AwtFontPrewarm.start();
        Display display = PlatformUI.createDisplay();
        // Take the workspace before anything uses it, or refuse: a second instance sharing it would share its
        // .metadata, the Local Vellum database, and the run-record its startup reconcile acts on (WorkspaceLock).
        Location instance = Platform.getInstanceLocation();
        Optional<WorkspaceLock.Refusal> refused = WorkspaceLock.acquire(instance);
        if (refused.isPresent()) {
            System.err.println("[vellum] " + refused.get().title() + ": " + refused.get().message());
            MessageDialog.openError(null, refused.get().title(), refused.get().message());
            display.dispose();
            return IApplication.EXIT_OK;
        }
        // Watch the UI thread for the "froze with no trace, process still alive" failure a hang produces (an
        // uncaught-exception handler cannot catch a hang — nothing is thrown). When the UI thread stops dispatching,
        // this dumps every thread's stack, so the blocking call is named instead of leaving an empty .log.
        UiFreezeWatchdog watchdog = UiFreezeWatchdog.start(display);
        try {
            int code = PlatformUI.createAndRunWorkbench(display, new WorkbenchAdvisor());
            return code == PlatformUI.RETURN_RESTART ? IApplication.EXIT_RESTART : IApplication.EXIT_OK;
        } finally {
            watchdog.stop();
            display.dispose();
            WorkspaceLock.release(instance); // after the workbench has stopped writing, and before a restart re-locks
        }
    }

    /**
     * Give every thread a last-resort logger for exceptions it does not catch. Eclipse already routes UI-thread
     * dispatch errors to the log, but a failure on a background thread — the Model Repositories role resolver, the
     * Model Explorer project opener, an SSE auto-update delivery — otherwise kills that thread with nothing written
     * anywhere, which is exactly the "crashes with no trace in the .log" symptom. This makes such a failure land a
     * stack trace in the platform log (and on stderr, so it survives even when the log cannot be written — e.g. an
     * {@link OutOfMemoryError}). It never rethrows or swallows: it only records, then defers to any handler that was
     * already installed, leaving the thread's fate unchanged.
     */
    private static void installUncaughtExceptionLogger() {
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                // stderr first and allocation-light: under OutOfMemoryError there may be no room to build a rich
                // message or reach the logger, but a bare println of an already-lit stack trace usually still works.
                System.err.println("[vellum] Uncaught " + error.getClass().getName()
                        + " on thread \"" + thread.getName() + "\"");
                error.printStackTrace(System.err);
                LOG.error(() -> "Uncaught exception on thread \"" + thread.getName() + "\"", error);
            } catch (Throwable loggingFailed) {
                // A handler that throws would replace the real crash with a useless one — never let that happen.
            } finally {
                if (previous != null) {
                    previous.uncaughtException(thread, error); // preserve whatever was there before us
                }
            }
        });
    }

    /**
     * A JVM shutdown-hook breadcrumb, to tell an <em>abrupt</em> workbench exit apart from a hard crash. If the
     * workbench "crashes" with an empty {@code .log}, this line on stderr (the Eclipse console) settles which it was:
     * present ⇒ the JVM ran its shutdown hooks, so it exited via {@code System.exit}/normal teardown, not a native
     * SIGSEGV (look for a {@code System.exit} caller or an {@code Error} out of the event loop); absent ⇒ the JVM was
     * killed or crashed natively without running hooks (look for an {@code hs_err_pid} file). Cheap and side-effect-free.
     */
    private static void installExitMarker() {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.err.println("[vellum] workbench JVM is exiting — shutdown hooks are running (not a hard native crash)");
        }, "vellum-workbench-exit-marker"));
    }

    @Override
    public void stop() {
        if (!PlatformUI.isWorkbenchRunning()) {
            return;
        }
        final IWorkbench workbench = PlatformUI.getWorkbench();
        final Display display = workbench.getDisplay();
        display.syncExec(() -> {
            if (!display.isDisposed()) {
                workbench.close();
            }
        });
    }
}
