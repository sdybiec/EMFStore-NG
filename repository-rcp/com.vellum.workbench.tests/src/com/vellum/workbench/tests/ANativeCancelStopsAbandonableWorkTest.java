package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.client.progress.Cancellation;
import com.humanfactor.emf.repository.client.progress.OperationAbandoned;
import com.humanfactor.emf.repository.client.progress.SafePoint;
import com.vellum.rcp.ui.BackgroundWork;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotButton;
import org.eclipse.ui.PlatformUI;
import org.junit.Test;

/**
 * A <b>native click on Cancel</b> in {@code BackgroundWork}'s progress dialog stops the work at its next
 * declared safe point — the dialogs being the last workbench surface with no native coverage.
 *
 * <h2>What the chain is, and why only a real click closes it</h2>
 * {@code BackgroundWork.abandonable} runs the work on a forked thread behind a {@code ProgressMonitorDialog},
 * handing it a {@code MonitorSink} as both sink and {@link Cancellation}. Pressing Cancel sets
 * {@code IProgressMonitor.isCanceled()}; the work's next {@code stopIfRequested} reads it through that binding
 * and throws {@link OperationAbandoned}, which travels out past the rest of the operation. {@code SyncHandler}
 * and {@code CommitHandler} both depend on exactly this for attachment uploads.
 *
 * <p>Every part of that is ordinary code except the first step, which is a user pressing a button. This test
 * presses it with {@link Display#post}: the event goes to the X server, back through SWT's event loop, and is
 * hit-tested by the {@code Button} itself.
 *
 * <h2>Geometry, after an expander taught this suite a lesson</h2>
 * A sweep across a tree's indent strip was deleted one commit ago for being 1-in-3 flaky: the expander arrow is
 * not reliably where any arithmetic puts it. <b>A button is a different risk class.</b> Its own bounds are its
 * clickable area — there is no glyph inside it to find — so the centre of {@code getBounds()} is the target by
 * construction rather than by guess. That is the distinction, not "buttons are bigger".
 *
 * <h2>Why the work loops on {@code stopIfRequested} and not on {@code requested()}</h2>
 * Because the design says so and a source scan enforces it. {@code Cancellation.requested()} is *"implemented
 * by bindings, not called by producers"* — a bare boolean is how a closed set of stopping places becomes an open
 * one — so the work here consults cancellation the way every producer in the tree does:
 * {@code Cancellation.guarded(stop).stopIfRequested(point)}.
 *
 * <p>The point is {@link SafePoint#BETWEEN_ATTACHMENT_UPLOADS}, and that choice is deliberate: {@code
 * SafePointsAreDeclaredTest} also asserts that <b>every declared safe point is reached</b>, so a test that
 * picked an otherwise-unused constant would satisfy that guard on production's behalf and hide the very thing
 * it checks. This constant is already reached by {@code BlobService.uploadPending}, so this test adds a caller
 * to a point that has one rather than inventing coverage.
 *
 * <p>Requires a display ({@code xvfb-run}); skipped, not failed, when the display refuses to post native input.
 */
public final class ANativeCancelStopsAbandonableWorkTest extends WorkbenchBotTest {

    private static final long PATIENCE_SECONDS = 30;
    private static final String TASK = "Uploading nothing in particular…";

    @Test
    public void clickingCancelStopsTheWorkAtItsNextSafePoint() throws InterruptedException {
        CountDownLatch working = new CountDownLatch(1);
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        AtomicBoolean ranToCompletion = new AtomicBoolean();

        // asyncExec, NOT the usual onUiThread: abandonable blocks the thread it is called on until the work
        // finishes, so driving the dialog from a syncExec would deadlock the test against itself.
        onUiThread((VoidResult) () -> PlatformUI.getWorkbench().getDisplay().asyncExec(() -> {
            try {
                BackgroundWork.abandonable(workbenchShell(), TASK, (sink, stop) -> {
                    Cancellation guarded = Cancellation.guarded(stop);
                    working.countDown();
                    long deadline = System.currentTimeMillis() + PATIENCE_SECONDS * 1000;
                    while (System.currentTimeMillis() < deadline) {
                        guarded.stopIfRequested(SafePoint.BETWEEN_ATTACHMENT_UPLOADS);
                        try {
                            Thread.sleep(10); // a stand-in for one attachment; this is the work, not a test wait
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(interrupted);
                        }
                    }
                    ranToCompletion.set(true);
                    return "never cancelled";
                });
            } catch (Throwable failure) {
                thrown.set(failure);
            }
        }));

        assertTrue("the work never started, so there is no dialog to cancel",
                working.await(PATIENCE_SECONDS, TimeUnit.SECONDS));

        try {
            nativeCancelStopsTheWork(thrown, ranToCompletion);
        } finally {
            stopTheWorkIfItIsStillRunning(thrown, ranToCompletion);
        }
    }

    private void nativeCancelStopsTheWork(AtomicReference<Throwable> thrown, AtomicBoolean ranToCompletion) {
        SWTBotButton cancel = bot.button("Cancel");
        Button button = cancel.widget;
        org.eclipse.swt.graphics.Point at = onUiThread((Result<org.eclipse.swt.graphics.Point>) () -> {
            Rectangle bounds = button.getBounds();
            return button.toDisplay(bounds.width / 2, bounds.height / 2);
        });
        NativeInput.click(button, at, "the progress dialog's Cancel button");

        bot.waitUntil(until(() -> thrown.get() != null || ranToCompletion.get(),
                () -> "a native click on Cancel neither stopped the work nor let it finish; the dialog is "
                        + (onUiThread((Result<Boolean>) () -> button.isDisposed()) ? "closed" : "still open")),
                PATIENCE_SECONDS * 1000);

        assertNull("the work ran to completion, so Cancel never reached it: " + thrown.get(),
                ranToCompletion.get() ? "ran to completion" : null);
        Throwable failure = thrown.get();
        assertTrue("Cancel stopped the work with " + failure + " rather than an OperationAbandoned, which is "
                + "what carries a stop out past the rest of an operation",
                failure instanceof OperationAbandoned);
        assertEquals("the stop was reported at a different safe point than the one the work was sitting at",
                SafePoint.BETWEEN_ATTACHMENT_UPLOADS, ((OperationAbandoned) failure).safePoint());
    }

    /**
     * When the native click never landed, the work is still running behind a modal progress dialog, and it runs for
     * the whole of its patience. That is not this test's business any more; it is the next tests'. A Windows run
     * with the workbench behind another window lost the native click here and then lost three more classes to the
     * dialog it left: each one's {@code resetBot} timed out waiting for <i>Progress Information</i> to close, and an
     * editor that needed focus inside the same thirty seconds never got it. So the test cancels its own work on the
     * way out, with SWTBot's synthetic click, which needs no foreground and posts no OS input. It does this only when
     * the work is still running, so a passing run is untouched, and it asserts nothing: whatever failed above has
     * already failed.
     */
    private void stopTheWorkIfItIsStillRunning(AtomicReference<Throwable> thrown, AtomicBoolean ranToCompletion) {
        if (thrown.get() != null || ranToCompletion.get()) {
            return;
        }
        try {
            bot.button("Cancel").click();
            bot.waitUntil(until(() -> thrown.get() != null || ranToCompletion.get(),
                    () -> "the work outlived a synthetic Cancel too"), PATIENCE_SECONDS * 1000);
        } catch (RuntimeException leftRunning) {
            System.err.println("[vellum] could not stop the abandonable work this test started; the next test may "
                    + "find its progress dialog open: " + leftRunning);
        }
    }

    // ---------------------------------------------------------------------------------------------------------

    private static Shell workbenchShell() {
        return PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell();
    }

    private static DefaultCondition until(BooleanSupplier test, java.util.function.Supplier<String> failure) {
        return new DefaultCondition() {
            @Override
            public boolean test() {
                return test.getAsBoolean();
            }

            @Override
            public String getFailureMessage() {
                return failure.get();
            }
        };
    }
}
