package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.fail;

import com.vellum.workbench.ui.actions.BackgroundWork;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.ui.PlatformUI;
import org.junit.Test;

/**
 * The seam that takes Commit, Update and Sync off the display thread, tested on the two things their callers
 * depend on: the work does not run on the display thread, and a failure comes back unchanged.
 *
 * <p>The second matters more than it looks. {@code CommitHandler}'s catch block asks the connectivity monitor
 * whether the client is offline and, if so, queues the user's commit for the reconnect drain rather than reporting
 * an error. A helper that wrapped the transport's exception — as {@code InvocationTargetException} does if it is
 * left alone — would have routed every offline commit to an error dialog and silently dropped the work that the
 * offline-first design exists to keep. That is the failure mode where a refactor looks harmless and loses data.
 */
public final class BackgroundWorkTest extends WorkbenchBotTest {

    /** A distinct type, so "unchanged" can mean the same object rather than merely the same message. */
    private static final class Refused extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Refused(String message) {
            super(message);
        }
    }

    private static Shell workbenchShell() {
        return PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell();
    }

    @Test
    public void theWorkRunsOffTheDisplayThread() {
        AtomicReference<Thread> ranOn = new AtomicReference<>();

        String value = onUiThread((Result<String>) () -> {
            ranOn.set(null);
            Thread display = Thread.currentThread();
            String result = BackgroundWork.run(workbenchShell(), "working", () -> {
                ranOn.set(Thread.currentThread());
                return "done";
            });
            assertNotSame("the work ran on the display thread — the workbench would still freeze",
                    display, ranOn.get());
            return result;
        });

        assertEquals("done", value);
        assertNotNull("the work ran at all — an assertion about which thread is vacuous if it did not", ranOn.get());
    }

    @Test
    public void aFailureComesBackUnchanged() {
        Refused thrown = new Refused("the server said no");
        try {
            onUiThread((Result<String>) () ->
                    BackgroundWork.run(workbenchShell(), "working", () -> {
                        throw thrown;
                    }));
            fail("the exception should have propagated to the caller");
        } catch (Refused caught) {
            assertSame("the same exception object, not a wrapper — CommitHandler's offline branch reads its type",
                    thrown, caught);
        }
    }
}
