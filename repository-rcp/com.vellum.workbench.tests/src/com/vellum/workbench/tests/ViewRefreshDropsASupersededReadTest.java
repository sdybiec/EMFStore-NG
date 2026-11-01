package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.vellum.workbench.ui.actions.ViewRefresh;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.IJobChangeListener;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * {@link ViewRefresh}'s second rule, which is the one nothing was checking: <b>the newest read wins</b>.
 *
 * <h2>Why this exists</h2>
 * The seam was built over two commits and its supersession had no test at all — the design ledger recorded that
 * gap in both of them: <i>"two commits of machinery, no test that races two reads"</i>. Everything else about the
 * seam is visible in a diff. This is not: it is a property of two reads and the order their results come back in,
 * so the only way to be wrong about it is at runtime, and the only way to find out is to run them.
 *
 * <p>It matters because of the direction it fails in. Without the generation check a slow fetch for the
 * previously selected project lands <em>after</em> a fast one for the current selection and leaves the view
 * showing the wrong thing — the class note calls that worse than the freeze it replaced, because a freeze is at
 * least honest about what it is showing. A view quietly displaying another project's history is not.
 *
 * <h2>What supersession is, which is narrower than it sounds</h2>
 * It drops the <b>render</b>, not the read. The older read runs to completion on its worker and its result is
 * thrown away on arrival; nothing is cancelled. So every test here asserts that the dropped read <em>ran</em> as
 * well as that it did not render — a negative about a read that never started would pass against a seam that
 * does nothing at all.
 *
 * <h2>Why the negatives are trustworthy</h2>
 * "It did not render" is a claim about something that has not happened yet, and a sleep would be the usual way
 * to pretend otherwise. Two barriers make it exact instead, and between them there is no gap for a late render
 * to arrive through:
 *
 * <ol>
 *   <li><b>The job finished.</b> A listener on the job manager waits for the read's own job — matched by a task
 *       name made unique per test — and {@code done} fires after the job body returns, which is after it has
 *       posted its {@code asyncExec}. So by the time this returns, the render is <em>queued</em>.</li>
 *   <li><b>The display drained.</b> One {@code syncExec} of nothing afterwards: SWT runs queued
 *       {@code asyncExec} runnables in order, so anything posted before it has either run or been dropped by the
 *       time it returns.</li>
 * </ol>
 *
 * <p>One assertion cannot be made that way and says so where it is: a read that should never have been
 * <em>scheduled</em> has no job to wait for, so {@link #anAlreadyDisposedWidgetIsNotEvenRead()} is a bounded
 * negative. Two seconds against work that would start in microseconds.
 *
 * <p>The guard control is a {@link Shell} that is never opened — a {@code Shell} is a {@code Control}, so it is
 * everything this seam needs, it can be disposed on purpose without taking a real view with it, and an invisible
 * one disturbs nothing else in the shared product this suite runs in.
 */
public final class ViewRefreshDropsASupersededReadTest extends WorkbenchBotTest {

    /** Generous: these waits are for work that takes milliseconds, and a timeout here is a failure, not a skip. */
    private static final long PATIENCE_SECONDS = 30;

    /** The control whose disposal cancels a render, and what supersession is scoped to by default. */
    private Shell guard;

    private final List<String> rendered = Collections.synchronizedList(new ArrayList<>());
    private final List<String> readsThatFinished = Collections.synchronizedList(new ArrayList<>());
    private final List<IJobChangeListener> listening = new ArrayList<>();

    @Before
    public void openTheGuardControl() {
        guard = onUiThread((Result<Shell>) () -> new Shell(Display.getCurrent()));
    }

    @After
    public void closeTheGuardControl() {
        listening.forEach(listener -> Job.getJobManager().removeJobChangeListener(listener));
        listening.clear();
        onUiThread((VoidResult) () -> {
            if (guard != null && !guard.isDisposed()) {
                guard.dispose();
            }
        });
    }

    /**
     * Two reads on one stream: the one that started first renders nothing, and the thread placement is checked
     * on the way past because nothing else asserts it.
     */
    @Test
    public void theOlderOfTwoRacingReadsIsNotRendered() throws InterruptedException {
        Thread displayThread = onUiThread((Result<Thread>) Thread::currentThread);
        AtomicReference<Thread> readOn = new AtomicReference<>();
        AtomicReference<Thread> renderOn = new AtomicReference<>();

        CountDownLatch holdTheOlderRead = new CountDownLatch(1);
        String olderTask = uniqueTask("the superseded read");
        CountDownLatch olderJobDone = whenJobFinishes(olderTask);
        read(olderTask, "one version", () -> {
            readOn.set(Thread.currentThread());
            waitFor(holdTheOlderRead);
            readsThatFinished.add("older");
            return "older";
        });

        CountDownLatch newerRendered = new CountDownLatch(1);
        onUiThread((VoidResult) () -> ViewRefresh.into(guard, "one version", uniqueTask("the newer read"),
                () -> {
                    readsThatFinished.add("newer");
                    return "newer";
                },
                value -> {
                    renderOn.set(Thread.currentThread());
                    rendered.add(value);
                    newerRendered.countDown();
                },
                failure -> rendered.add("FAILED " + failure)));
        assertTrue("the newer read never rendered, so there is nothing for the older one to lose to",
                newerRendered.await(PATIENCE_SECONDS, TimeUnit.SECONDS));

        holdTheOlderRead.countDown();
        assertTrue("the superseded read's job never finished", olderJobDone.await(PATIENCE_SECONDS,
                TimeUnit.SECONDS));
        drainTheDisplay();

        assertEquals("the superseded read rendered anyway, so a stale answer can overwrite a fresh one",
                List.of("newer"), List.copyOf(rendered));
        assertTrue("the superseded read never ran, so this asserts nothing about supersession: "
                + readsThatFinished, readsThatFinished.contains("older"));
        assertNotSame("the read ran on the display thread, which is the freeze this seam exists to remove",
                displayThread, readOn.get());
        assertSame("the render did not run on the display thread, so it may not touch a widget",
                displayThread, renderOn.get());
    }

    /**
     * The {@code stream} parameter earns its keep: a read on another stream is not superseded.
     *
     * <p>This is the assertion the lazy history tree depends on. Each expanded version row reads its own change
     * package, and with supersession scoped to the control, expanding a second row would discard the first row's
     * result — leaving a row stuck on its placeholder with nothing to say why. The failure is silent and in the
     * wrong direction, which is why the parameter exists and why this is a test rather than a comment.
     */
    @Test
    public void aReadOnAnotherStreamIsNotSuperseded() throws InterruptedException {
        CountDownLatch holdTheFirstRow = new CountDownLatch(1);
        String firstTask = uniqueTask("row A");
        CountDownLatch firstJobDone = whenJobFinishes(firstTask);
        read(firstTask, "version A", () -> {
            waitFor(holdTheFirstRow);
            readsThatFinished.add("A");
            return "A";
        });

        CountDownLatch secondRendered = new CountDownLatch(1);
        onUiThread((VoidResult) () -> ViewRefresh.into(guard, "version B", uniqueTask("row B"),
                () -> {
                    readsThatFinished.add("B");
                    return "B";
                },
                value -> {
                    rendered.add(value);
                    secondRendered.countDown();
                },
                failure -> rendered.add("FAILED " + failure)));
        assertTrue("row B never rendered", secondRendered.await(PATIENCE_SECONDS, TimeUnit.SECONDS));

        holdTheFirstRow.countDown();
        assertTrue("row A's job never finished", firstJobDone.await(PATIENCE_SECONDS, TimeUnit.SECONDS));
        drainTheDisplay();

        assertEquals("row A's result was dropped although it was read for a different stream — every row after "
                + "the first would keep its placeholder", List.of("B", "A"), List.copyOf(rendered));
    }

    /** A view closed while its read is in flight renders nothing, and does not take the UI thread down with it. */
    @Test
    public void aReadWhoseWidgetIsDisposedRendersNothing() throws InterruptedException {
        CountDownLatch holdTheRead = new CountDownLatch(1);
        String task = uniqueTask("the read whose view closes");
        CountDownLatch jobDone = whenJobFinishes(task);
        read(task, "one version", () -> {
            waitFor(holdTheRead);
            readsThatFinished.add("closed");
            return "answer";
        });

        onUiThread((VoidResult) () -> guard.dispose());
        holdTheRead.countDown();
        assertTrue("the read's job never finished", jobDone.await(PATIENCE_SECONDS, TimeUnit.SECONDS));
        drainTheDisplay();

        assertTrue("the read never ran, so this says nothing about rendering into a disposed widget",
                readsThatFinished.contains("closed"));
        assertEquals("something rendered into a disposed widget — an SWTException from the UI thread, far from "
                + "whatever scheduled the read", List.of(), List.copyOf(rendered));
    }

    /**
     * A control already disposed when the read is asked for is not read at all.
     *
     * <p>The one bounded negative here, and it has to be: the early return means no job is ever scheduled, so
     * there is nothing whose completion could be waited for. Two seconds, against work that would begin in
     * microseconds if the guard clause were gone.
     */
    @Test
    public void anAlreadyDisposedWidgetIsNotEvenRead() throws InterruptedException {
        CountDownLatch readStarted = new CountDownLatch(1);
        onUiThread((VoidResult) () -> {
            guard.dispose();
            ViewRefresh.into(guard, "one version", uniqueTask("never scheduled"),
                    () -> {
                        readStarted.countDown();
                        return "answer";
                    },
                    rendered::add,
                    failure -> rendered.add("FAILED " + failure));
        });

        assertFalse("a read was scheduled for a control that was already disposed", readStarted.await(2,
                TimeUnit.SECONDS));
        assertEquals(List.of(), List.copyOf(rendered));
    }

    // ---------------------------------------------------------------------------------------------------------

    /** Schedules a read whose result is appended to {@link #rendered}, from the display thread as callers do. */
    private void read(String taskName, Object stream, Supplier<String> body) {
        onUiThread((VoidResult) () -> ViewRefresh.into(guard, stream, taskName, body, rendered::add,
                failure -> rendered.add("FAILED " + failure)));
    }

    /**
     * A latch that opens when the job named {@code taskName} is done — which is after it has posted its render.
     *
     * <p>Matched by name because {@code Job.create} gives a job no family to find it by, and the name is this
     * test's own string. Unique per call, so two reads in one test are never confused for each other.
     */
    private CountDownLatch whenJobFinishes(String taskName) {
        CountDownLatch done = new CountDownLatch(1);
        IJobChangeListener listener = new JobChangeAdapter() {
            @Override
            public void done(IJobChangeEvent event) {
                if (event.getJob() != null && taskName.equals(event.getJob().getName())) {
                    done.countDown();
                }
            }
        };
        listening.add(listener);
        Job.getJobManager().addJobChangeListener(listener);
        return done;
    }

    /** Everything {@code asyncExec}'d before this call has run, or been dropped, by the time it returns. */
    private static void drainTheDisplay() {
        onUiThread((VoidResult) () -> {
            // Nothing. SWT runs queued asyncExec runnables in order, so arriving here is the proof.
        });
    }

    private static String uniqueTask(String what) {
        return "ViewRefresh test: " + what + " " + UUID.randomUUID();
    }

    /** Blocks a read until the test releases it; a timeout fails the read rather than hanging the suite. */
    private static void waitFor(CountDownLatch latch) {
        try {
            if (!latch.await(PATIENCE_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("the test never released this read");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while held", interrupted);
        }
    }
}
