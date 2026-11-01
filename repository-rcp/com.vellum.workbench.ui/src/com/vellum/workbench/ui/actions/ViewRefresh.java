package com.vellum.workbench.ui.actions;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.swt.widgets.Control;

/**
 * Reads something from the server for a view, off the display thread, and renders the result back on it.
 *
 * <h2>Why this is not {@link BackgroundWork}</h2>
 * {@code BackgroundWork} opens a <b>modal</b> dialog, and for a handler that is right: the user asked for one
 * thing, and until it is done there is nothing else to do. A view refresh is the opposite in every respect. It
 * is not asked for — a selection landing on a project, a timer tick, an auto-update event and a part opening all
 * trigger one — so a modal dialog would take the workbench away from a user who did nothing. It can be
 * superseded, because the answer to "what is the history of the thing that is selected now" stops mattering the
 * moment the selection moves. And it can outlive its widget, because a view can be closed while its read is in
 * flight.
 *
 * <p>So this is a different seam with a different contract, and the three differences are the three rules:
 *
 * <ol>
 *   <li><b>No dialog.</b> The read runs as an Eclipse {@link Job}, which the platform already reports in the
 *       status line and the Progress view. Nothing is taken away from the user.</li>
 *   <li><b>The newest read wins.</b> Reads are superseded per {@code guard} control: when a second read starts
 *       before the first has rendered, the first's result is <b>dropped</b>. Without this a slow fetch for the
 *       previously selected project can land after a fast one for the current selection and leave the view
 *       showing the wrong thing — which is worse than the freeze it replaced, because a freeze is at least
 *       honest about what it is showing.</li>
 *   <li><b>A disposed widget renders nothing.</b> Checked twice, because both are reachable: once before
 *       scheduling, and once inside the {@code asyncExec}, by which time the view may have been closed. The
 *       second check is the one that matters; without it a closed view's refresh throws
 *       {@code SWTException: Widget is disposed} from the UI thread, far from the code that scheduled it.</li>
 * </ol>
 *
 * <h2>What may be read through here, and what may not</h2>
 * <b>A read, not a write.</b> The same single-writer rule {@code BackgroundWork} states applies and is tighter
 * here: that one at least runs behind a modal dialog, so the user is not editing while it works. This one does
 * not, so work handed to it runs <em>concurrently with editing</em>. It is for pulling a server's answer into a
 * view model — a project listing, a permission table, a version graph. A commit, an update apply, or anything
 * that mutates the project model must not come through here, and a discrete action the user explicitly asked for
 * belongs on {@code BackgroundWork} instead, where it gets the modal round it deserves.
 *
 * <p>{@code render} and {@code failed} both run on the display thread and may touch widgets. {@code read} runs on
 * a worker and may not — so a caller captures what it needs into locals first, which also makes supersession
 * safe: the read works on what was bound when it started, not on whatever the field holds when it finishes.
 */
public final class ViewRefresh {

    /**
     * The generation of the latest read scheduled for each guard control, so a superseded result can be dropped.
     *
     * <p>Keyed by the control rather than by the view because a view has one viewer and one set of rows; two
     * reads racing for the same viewer are exactly what supersession is about. Entries are removed when the
     * control is disposed, which is also the only reason a dispose listener is registered here.
     */
    private static final Map<Control, Map<Object, AtomicLong>> GENERATIONS = new ConcurrentHashMap<>();

    private ViewRefresh() {
    }

    /** Reads with supersession scoped to the guard itself — one read at a time for that control. */
    public static <T> void into(Control guard, String taskName, Supplier<T> read, Consumer<T> render,
                                Consumer<RuntimeException> failed) {
        into(guard, guard, taskName, read, render, failed);
    }

    /**
     * Runs {@code read} on a worker and hands its result to {@code render} on the display thread.
     *
     * <p>Call from the display thread. A {@link RuntimeException} out of {@code read} goes to {@code failed}
     * rather than to an error dialog: a view that cannot reach its server renders empty or stale, and a
     * selection change is not an occasion to interrupt anyone. Both callbacks are skipped when the read has been
     * superseded or {@code guard} has been disposed.
     *
     * @param guard    the control whose disposal cancels the render
     * @param stream   what supersession is scoped to. The guard itself for a view with one set of rows; something
     *                 finer when a view has <b>independent</b> reads in flight at once, which a lazy tree does —
     *                 expanding two version rows must not make the second drop the first, so each row's own id is
     *                 its stream. Getting this wrong is silent, and in exactly the wrong direction: the reads all
     *                 run and the earlier results are discarded
     * @param taskName what the platform shows in the status line while the read runs
     */
    public static <T> void into(Control guard, Object stream, String taskName, Supplier<T> read,
                                Consumer<T> render, Consumer<RuntimeException> failed) {
        if (guard == null || guard.isDisposed()) {
            return;
        }
        Map<Object, AtomicLong> streams = GENERATIONS.computeIfAbsent(guard, control -> {
            control.addDisposeListener(disposed -> GENERATIONS.remove(control));
            return new ConcurrentHashMap<>();
        });
        AtomicLong generation = streams.computeIfAbsent(stream, key -> new AtomicLong());
        long mine = generation.incrementAndGet();
        // Read here, on the display thread, while the control is known alive. `Control.getDisplay()` throws on a
        // disposed widget, so reading it inside the job would be the SWTException this method exists to avoid —
        // and the Display outlives every control on it, so holding it is safe.
        org.eclipse.swt.widgets.Display display = guard.getDisplay();
        Job.create(taskName, monitor -> {
            T value = null;
            RuntimeException thrown = null;
            try {
                value = read.get();
            } catch (RuntimeException readFailed) {
                thrown = readFailed;
            }
            T readValue = value;
            RuntimeException readFailure = thrown;
            display.asyncExec(() -> {
                if (guard.isDisposed() || generation.get() != mine) {
                    return; // the view closed, or a newer read is already the answer
                }
                if (readFailure != null) {
                    failed.accept(readFailure);
                } else {
                    render.accept(readValue);
                }
            });
        }).schedule();
    }
}
