package com.vellum.rcp.ui;

import com.humanfactor.emf.repository.clientkit.host.OneReadAtATime;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;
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
 *
 * <h2>What rule 2 is worth, measured rather than claimed</h2>
 * Less than the call sites say, and it is worth knowing before writing another one. With the generation check
 * deleted — supersession gone entirely — <b>the whole workbench UI suite passes</b>; only the seam's own test
 * notices. Two reasons, and both are properties of the callers rather than of this class:
 *
 * <ul>
 *   <li><b>Most renders do not consume the read's value.</b> {@code HistoryBrowserView.showFor} and
 *       {@code refresh} render {@code ignored -> applyRows()}, which re-reads the view's bound model, and
 *       {@code ModelRepositoriesView} computes its roots from view state on the worker. A stale render there
 *       repaints what is bound <em>now</em>. {@code showFor}'s failure path says so in code rather than in prose:
 *       {@code clearHistory} checks {@code history == stale} by hand, because that one has to be right even
 *       when the render is dropped.</li>
 *   <li><b>The views re-render themselves.</b> Every path that renders here is also reached from a model change
 *       listener, so a stale paint is corrected by the next one. What supersession prevents is the
 *       <em>intermediate</em> paint — a slow answer for a project the user has moved off, visible until
 *       something else re-renders — not a lasting wrong state.</li>
 * </ul>
 *
 * <p>So this is a flicker guard with teeth, not a correctness lock, and a caller that needs the second thing has
 * to write it the way {@code clearHistory} does. An attempt to prove rule 2 through the real History Browser is
 * recorded in the design ledger for 2026-11-01: it passed with the check deleted, which is what a vacuous test
 * looks like from the outside.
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

    /**
     * Where the read runs, so that something other than an Eclipse {@code Job} can run it.
     *
     * <p><b>A seam, for the reason {@code UiExecutor} is one</b> — and it arrived from the other side. An
     * embedder's widget tests could not drive this method at all: {@code Job.create(..).schedule()} hands the
     * read to the platform's job manager, which a plain {@code Shell} in a unit test has no deterministic
     * handle on, so their part tests pass their own executor instead and that is what makes them repeatable.
     * The same seam one layer out is {@code UiExecutor}, which this kit already binds; this is its twin for
     * the hop in the other direction.
     *
     * <p>{@link #onAJob} is the default and is what every workbench caller gets. A test passes
     * {@code Runnable::run}, which makes the read inline — the render still arrives through
     * {@code Display.asyncExec}, so one event-loop drain is the whole of "and then the answer came back".
     */
    public interface Elsewhere {

        /** Runs {@code read} off the display thread, however the host prefers to. */
        void run(String taskName, Runnable read);
    }

    /**
     * The platform's job manager, which reports in the status line and the Progress view.
     *
     * <p>The default precisely because nothing is taken away from the user: a view refresh is not asked for,
     * so it must not open a dialog, and a {@code Job} is how Eclipse shows unasked-for work.
     */
    public static Elsewhere onAJob() {
        // A block lambda, not an expression one: Job.create is overloaded on ICoreRunnable and
        // IJobFunction, and `monitor -> read.run()` is ambiguous between them.
        return (taskName, read) -> Job.create(taskName, monitor -> {
            read.run();
        }).schedule();
    }

    /**
     * The bounded read, bound to a control: {@link OneReadAtATime} over this display and this widget.
     *
     * <p><b>For a view something DRIVES</b>, where {@link #into} is for a view that is asked. A caller on a
     * clock — a player bar following the track, a pane following a selection that moves with the arrow keys —
     * would make {@code into} start a job per tick and discard all but the last answer, having already paid
     * for them. {@code OneReadAtATime} keeps one read in the air and coalesces the rest. Its javadoc argues
     * the difference; this method is the three lines that make it an SWT one.
     *
     * <p>The state machine is SWT-free and lives in the client kit for ADR 0004's reason, so a CLI or the web
     * client can drive it too. What is here is what only an RCP host can supply: the loop, through
     * {@link DisplayUiExecutor}, and the liveness of a {@code Control}.
     *
     * @param nothing what an absent key renders — an empty view rather than a read of nothing
     */
    public static <K, T> OneReadAtATime<K, T> drivenInto(
            Control guard, String taskName, Function<K, T> read, T nothing) {
        org.eclipse.swt.widgets.Display display = guard.getDisplay();
        return new OneReadAtATime<>(
                read,
                nothing,
                work -> Job.create(taskName, monitor -> {
                    work.run();
                }).schedule(),
                new DisplayUiExecutor(),
                () -> !display.isDisposed() && !guard.isDisposed());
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
        into(guard, stream, taskName, read, render, failed, onAJob());
    }

    /**
     * {@link #into(Control, Object, String, Supplier, Consumer, Consumer)} with the worker hop supplied.
     *
     * <p>Every word of that method's contract holds. What changes is only where {@code read} runs, which is
     * what lets a widget test drive this deterministically — see {@link Elsewhere}.
     */
    public static <T> void into(Control guard, Object stream, String taskName, Supplier<T> read,
                                Consumer<T> render, Consumer<RuntimeException> failed, Elsewhere elsewhere) {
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
        elsewhere.run(taskName, () -> {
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
        });
    }
}
