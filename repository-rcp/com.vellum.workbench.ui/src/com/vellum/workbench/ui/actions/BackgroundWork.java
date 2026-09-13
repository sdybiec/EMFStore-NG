package com.vellum.workbench.ui.actions;

import java.lang.reflect.InvocationTargetException;
import com.humanfactor.emf.repository.client.progress.ProgressSink;
import java.util.function.Function;
import java.util.function.Supplier;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jface.dialogs.ProgressMonitorDialog;
import org.eclipse.swt.widgets.Shell;

/**
 * Runs a server call off the display thread, so the workbench keeps painting while it waits.
 *
 * <h2>The defect this exists for</h2>
 * Commit, Update and Sync each called straight through to the transport from {@code execute(...)} — on the SWT
 * display thread. A slow round trip therefore did not draw a bad progress bar; it <b>froze the workbench</b>, and
 * the window manager painted the not-responding ghost over it. A progress monitor threaded into a call that still
 * blocks the event loop would have repainted nothing: the monitor's own widget cannot be drawn by the thread that
 * is busy. The work has to move first, and progress is what becomes reportable once it has.
 *
 * <h2>Why modal, and why not cancellable</h2>
 * Modal because the model-mutating half of Update and Sync still runs on the display thread (see below), so the
 * window this opens is one in which the user must not be editing. Not cancellable because cancelling a Vellum
 * server call is not currently a thing that can be done honestly: once the request is on the wire it is the
 * ack-lost case the idempotent commit token exists to survive, and a button that stops listening while calling
 * itself <em>Cancel</em> would be believed. See
 * {@code docs/design/client-progress-and-cancellation.md}.
 *
 * <h2>What may be run through here, and what may not</h2>
 * <b>Only work that does not mutate the project model.</b> The single-writer contract — the one
 * {@code AutoUpdateManager}, {@code OutboxPusher} and {@code PresenceManager} all hop onto the writer loop to
 * honour — says model mutation is serialized with editing on that loop, which in this workbench is the display
 * thread. So a network fetch, a blob upload, a commit (the SDK's own outbox drain commits off the writer loop for
 * this reason) and opening a project space are all fine here; applying an update span is not, and stays where it
 * is until the fetch and the apply are separable.
 *
 * <p>That is a real residual and not a rounding error: an Update still freezes for as long as its apply takes.
 * What has gone is the network wait, which is the part that varies with the server, the link and the other
 * clients — and so the part that produced the complaint.
 */
public final class BackgroundWork {

    private BackgroundWork() {
    }

    /**
     * Runs {@code work} on a forked thread behind a modal progress dialog and returns its result.
     *
     * <p>A {@link RuntimeException} thrown by {@code work} is rethrown here <b>unchanged</b>, on the display
     * thread, so a caller's existing {@code catch} still sees exactly what it saw when the call was inline. That
     * matters for more than tidiness: Commit's catch block reads the connectivity monitor and queues the commit
     * for the offline drain, and a wrapped exception would have routed an offline commit to an error dialog and
     * lost the user's work.
     */
    public static <T> T run(Shell shell, String taskName, Supplier<T> work) {
        Object[] result = new Object[1];
        try {
            new ProgressMonitorDialog(shell).run(true, false, monitor -> {
                monitor.beginTask(taskName, IProgressMonitor.UNKNOWN);
                try {
                    result[0] = work.get();
                } finally {
                    monitor.done();
                }
            });
        } catch (InvocationTargetException failed) {
            throw rethrow(failed.getCause());
        } catch (InterruptedException interrupted) {
            // Not reachable while this dialog is uncancellable, and restored rather than swallowed anyway: a
            // swallowed interrupt is how a shutdown stops being able to stop anything.
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while " + taskName, interrupted);
        }
        @SuppressWarnings("unchecked")
        T value = (T) result[0];
        return value;
    }

    /**
     * Runs {@code work} off the display thread, handing it a {@link ProgressSink} bound to the dialog's monitor.
     *
     * <p>The sink is what makes the dialog say anything beyond its title: without it the monitor is opened,
     * pinned at indeterminate for the length of the call, and closed. With it, a producer that knows a real
     * denominator — blob upload is the one that does — turns the same dialog into <em>3 of 7</em>.
     *
     * <p>Eclipse's monitor from {@code IRunnableWithProgress} is documented safe to call from the forked thread,
     * so nothing is marshalled here. The sink is {@linkplain ProgressSink#guarded guarded} by the seam that
     * accepts it, so a disposed widget cannot take the commit down with it.
     */
    public static <T> T reporting(Shell shell, String taskName, Function<ProgressSink, T> work) {
        Object[] result = new Object[1];
        try {
            new ProgressMonitorDialog(shell).run(true, false, monitor -> {
                monitor.beginTask(taskName, IProgressMonitor.UNKNOWN);
                try {
                    result[0] = work.apply(new MonitorSink(monitor));
                } finally {
                    monitor.done();
                }
            });
        } catch (InvocationTargetException failed) {
            throw rethrow(failed.getCause());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while " + taskName, interrupted);
        }
        @SuppressWarnings("unchecked")
        T value = (T) result[0];
        return value;
    }

    /**
     * The Eclipse binding of {@link ProgressSink}.
     *
     * <p>A nested {@code beginTask} on the same monitor is not allowed, so a producer's task becomes a
     * {@code subTask} under the one this dialog already opened, and its units are forwarded as {@code worked}.
     * An {@link ProgressSink#UNKNOWN} total leaves the outer monitor indeterminate, which is what it already is —
     * the honest rendering of a producer that does not yet know how much there is to do.
     */
    private record MonitorSink(IProgressMonitor monitor) implements ProgressSink {

        @Override
        public void begin(String task, int total) {
            monitor.subTask(total == ProgressSink.UNKNOWN ? task : task + "…");
        }

        @Override
        public void step(String detail) {
            monitor.subTask(detail);
        }

        @Override
        public void worked(int units) {
            monitor.worked(units);
        }

        @Override
        public void done() {
            monitor.subTask("");
        }
    }

    /** Runs {@code work} with no result. */
    public static void run(Shell shell, String taskName, Runnable work) {
        run(shell, taskName, () -> {
            work.run();
            return null;
        });
    }

    private static RuntimeException rethrow(Throwable cause) {
        if (cause instanceof RuntimeException runtime) {
            return runtime;
        }
        if (cause instanceof Error error) {
            throw error;
        }
        return new IllegalStateException(cause == null ? "the background task failed" : cause.getMessage(), cause);
    }
}
