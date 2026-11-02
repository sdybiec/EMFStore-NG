package com.vellum.workbench.tests;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.vellum.workbench.ui.session.WorkbenchContext;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.swt.SWT;
import org.eclipse.swt.SWTException;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.ui.PlatformUI;
import org.junit.Test;

/**
 * {@code WorkbenchContext} notifies its session listeners <b>on whatever thread published</b>, and a listener that
 * touches a widget without marshalling fails loudly.
 *
 * <h2>Why this exists: a claim this campaign got backwards</h2>
 * {@code WorkbenchContext}'s class note has always said it — <i>"Session-change listeners may be notified off the
 * UI thread; a listener that touches widgets must marshal onto its display (as the views do)"</i> — and nothing
 * asserted it. So when {@code LocalServerReaper.reconcile} moved onto a {@code Job}, its publish was wrapped in
 * an {@code asyncExec} on the opposite belief: that notifying from a worker would be Invalid thread access. That
 * commit called it <i>"the one that would have been a real defect rather than a lint"</i>. It was neither; the
 * {@code asyncExec} was withdrawn, and this test is what stops the question being re-litigated by reasoning.
 *
 * <p><b>In this workbench, listeners marshal and publishers do not have to.</b> All six registered session
 * listeners do it: {@code ModelRepositoriesView} and {@code ManageLocalDataView} through {@code *Async} methods,
 * {@code ModelExplorerView} through an {@code asyncExec} inside {@code onSessionChanged} — whose prologue calls
 * only {@code isDisposed()} and {@code getDisplay()}, both thread-safe in SWT — and the four services through
 * their own. The same convention holds one layer out: {@code LocalServerSourceProvider} re-fires on the UI thread
 * <i>"because the start job and the shutdown hook change it off the UI thread"</i>.
 *
 * <h2>An isolated context, deliberately</h2>
 * Both tests build their own {@link WorkbenchContext} rather than publishing into the ambient one. That is not
 * tidiness: {@code docs/published/the-stranded-context.html} is the postmortem of eleven UI tests that passed
 * alone and failed together because a sibling swapped the process-wide session out from under views already
 * watching it. Publishing into the shared context to observe a thread would risk exactly that, and would also
 * replace its registry — dropping a second server if a multi-server test had left one registered.
 *
 * <p>What that costs is stated rather than hidden: these tests prove the <em>contract</em> and the
 * <em>hazard</em>, not that every live listener honours it. That last claim is still read from the six sources
 * named above, and the thing that would settle it is a derived guard over the compiled listeners rather than
 * another test.
 *
 * <h2>Noticed in passing, and raised rather than changed</h2>
 * {@code WorkbenchContext.notifyListeners} is a bare {@code for} loop with <b>no per-listener try/catch</b>, so
 * one throwing listener aborts the notification of every listener after it and propagates into the publisher.
 * Its sibling one layer out does the opposite: {@code LocalServer.fire()} catches {@code RuntimeException} per
 * listener, with the comment <i>"a listener (e.g. a disposed source provider during shutdown) must not block
 * server teardown"</i> — the same hazard, guarded in one place and not the other.
 *
 * <p>Not changed here. Swallowing exceptions in a notification loop is a decision with two defensible answers
 * and it can hide real failures; the second test below is careful to catch inside its own listener so it
 * exercises the thread check without turning into a test of this. Recorded so the inconsistency is a known one.
 */
public final class SessionListenersRunOnThePublishersThreadTest extends WorkbenchBotTest {

    @Test
    public void aPublishFromAWorkerNotifiesItsListenersOnThatWorker() {
        WorkbenchContext isolated = new WorkbenchContext();
        AtomicReference<Thread> notifiedOn = new AtomicReference<>();
        AtomicReference<Boolean> sawADisplay = new AtomicReference<>();
        isolated.addSessionListener(() -> {
            notifiedOn.set(Thread.currentThread());
            sawADisplay.set(Display.getCurrent() != null);
        });

        // The JUnit thread, which is not the display thread (the harness runs useUIThread=false) — the situation
        // of every job and executor in this workbench that publishes a session.
        isolated.setRepositorySession(null);

        assertNotNull("the listener was never notified, so nothing here was observed", notifiedOn.get());
        assertSame("the listener did not run on the thread that published — if WorkbenchContext had started "
                        + "marshalling, every caller's reasoning about its own thread would change",
                Thread.currentThread(), notifiedOn.get());
        assertTrue("the publishing thread had a Display, so this run says nothing about the off-thread case",
                Boolean.FALSE.equals(sawADisplay.get()));
    }

    @Test
    public void aListenerThatForgetsToMarshalFailsRatherThanMisbehaving() {
        Shell shell = onUiThread((Result<Shell>) () ->
                PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell());

        WorkbenchContext isolated = new WorkbenchContext();
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        isolated.addSessionListener(() -> {
            try {
                shell.getText(); // checkWidget(), so UI-thread-only — exactly what a careless listener would do
            } catch (Throwable failure) {
                thrown.set(failure);
            }
        });

        isolated.setRepositorySession(null);

        Throwable failure = thrown.get();
        assertNotNull("a listener touched a widget from a worker and SWT allowed it. Then the convention this "
                + "workbench relies on — listeners marshal, publishers need not — is unenforced, and a "
                + "forgetful listener would corrupt the UI quietly instead of failing", failure);
        assertTrue("the listener failed with " + failure + " rather than SWT's thread check, so this says "
                        + "nothing about which thread it ran on",
                failure instanceof SWTException swt && swt.code == SWT.ERROR_THREAD_INVALID_ACCESS);
    }
}
