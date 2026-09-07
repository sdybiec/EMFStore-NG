package com.vellum.workbench.tests;

import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * The harness every other test in this bundle now depends on: a failure on the UI thread must reach JUnit.
 *
 * <p>{@code WorkbenchBotTest.onUiThread} exists because {@code UIThreadRunnable.syncExec} loses one. SWTBot hands
 * the body to {@code Display.syncExec}, and the Eclipse workbench installs a display exception handler that logs
 * rather than rethrows — so an {@code AssertionError} inside a {@code syncExec} is written to the workbench log and
 * the test reports green. Sixty-eight assertions across this bundle were inert for that reason.
 *
 * <p>Both halves are pinned here. The first is a canary on SWTBot: it asserts the swallowing still happens, so if a
 * future version fixes it we find out by this test failing, and can drop the helper. The second is the guarantee
 * the rest of the suite rests on. Neither is hypothetical — the first version of the command-boundary guards was
 * written inside {@code syncExec} and stayed green with the production code they protected reverted.
 */
public class UiThreadFailuresReachJUnitTest extends WorkbenchBotTest {

    /** Canary: SWTBot still swallows. When this fails, {@code onUiThread} can be retired. */
    @Test
    public void aFailureInsideRawSyncExecIsStillSwallowed() {
        boolean[] ran = new boolean[1];
        UIThreadRunnable.syncExec((VoidResult) () -> {
            ran[0] = true;
            throw new AssertionError("RAW syncExec failure — if this test passes, it was swallowed");
        });
        assertTrue("the body must actually run — if it did not, this proves nothing about swallowing", ran[0]);
        // Reaching this line at all is the point: the AssertionError above never arrived.
    }

    /** The guarantee: what onUiThread runs can fail the test. */
    @Test
    public void aFailureInsideOnUiThreadReachesJUnit() {
        AssertionError propagated = null;
        try {
            onUiThread(() -> {
                throw new AssertionError("deliberate");
            });
        } catch (AssertionError caught) {
            propagated = caught;
        }
        assertNotNull("onUiThread must let a UI-thread failure fail the test, or every assertion using it is inert",
                propagated);
        assertEquals("deliberate", propagated.getMessage());
    }
}
