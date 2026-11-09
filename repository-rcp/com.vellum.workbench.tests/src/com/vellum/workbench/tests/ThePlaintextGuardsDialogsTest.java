package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.vellum.rcp.ui.PlaintextConnectionGuard;
import com.vellum.rcp.ui.PlaintextPolicy;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swtbot.swt.finder.results.BoolResult;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotShell;
import org.eclipse.ui.PlatformUI;
import org.junit.After;
import org.junit.Test;

/**
 * The interactive half of {@link PlaintextConnectionGuard}: refuse <b>blocks</b> with an explanation, warn
 * <b>asks</b> and honours the answer, allow says nothing.
 *
 * <h2>Why this exists</h2>
 * The ledger entry that closed the pure half named this as the part still uncovered: <i>"nothing tests the
 * dialogs. {@code permitInteractive} opens a MessageDialog and the two cases that matter — refuse blocks, warn
 * asks — are covered only by reading."</i> They now are not. This is the last unexercised branch of the method
 * whose lexical rule turned out to have a twelve-week-old hole in it, so "covered only by reading" is a
 * description with a track record here.
 *
 * <h2>asyncExec, because a modal dialog blocks the thread that opened it</h2>
 * {@code MessageDialog.openError} and {@code openConfirm} do not return until dismissed. Driving them from
 * {@code onUiThread} — a {@code syncExec} — would park the JUnit thread waiting for a dialog only the JUnit
 * thread can click. So the call is posted with {@code asyncExec} and this thread stays free to answer it, the
 * same shape {@code TheMergeReactionReadsItsInboxOffTheDisplayThreadTest} uses and for the same reason.
 *
 * <p>The two non-blocking cases are the opposite: they must <b>not</b> open anything, so they run synchronously
 * on the display thread and a dialog appearing would hang them. That asymmetry is the test, not an accident of
 * style.
 */
public final class ThePlaintextGuardsDialogsTest extends WorkbenchBotTest {

    private static final String EXPOSED = "vellum.example.com";
    private static final long PATIENCE_MS = 30_000;

    /**
     * Leaves the workbench shell active, and closes anything a failing case stranded.
     *
     * <p>Not tidiness: a case that fails with a modal dialog open leaves it open, and
     * {@code osgi.noShutdown=false} cannot close a workbench with a modal child — surefire writes the report and
     * the test JVM then never exits, turning a clean red into a CI timeout. Measured earlier in this campaign:
     * the report was on disk in 21.5 s and the process sat alive for ten minutes.
     */
    @After
    public void closeAnythingStranded() {
        onUiThread((VoidResult) () -> {
            Shell workbench = PlatformUI.getWorkbench().getActiveWorkbenchWindow() == null
                    ? null
                    : PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell();
            for (Shell stranded : PlatformUI.getWorkbench().getDisplay().getShells()) {
                if (stranded != workbench && !stranded.isDisposed()) {
                    stranded.close();
                }
            }
            if (workbench != null) {
                workbench.forceActive();
            }
        });
    }

    @Test
    public void refuseBlocksTheConnectAndSaysWhy() {
        AtomicReference<Boolean> permitted = answerAsync(PlaintextPolicy.REFUSE);

        SWTBotShell blocked = bot.shell("Insecure connection blocked");
        blocked.activate();
        assertTrue("the explanation must name the host the password would have gone to: " + messageOf(blocked),
                messageOf(blocked).contains(EXPOSED));
        assertFalse("and must not name a preference page — this guard is in the reusable kit and does not know "
                        + "whether the host has one: " + messageOf(blocked),
                messageOf(blocked).contains("Vellum"));
        blocked.bot().button("OK").click();

        bot.waitUntil(until(() -> permitted.get() != null, "the guard never returned"), PATIENCE_MS);
        assertEquals("refuse must block", Boolean.FALSE, permitted.get());
    }

    @Test
    public void warnAsksAndProceedsWhenTheUserConfirms() {
        AtomicReference<Boolean> permitted = answerAsync(PlaintextPolicy.WARN);

        SWTBotShell asked = bot.shell("Insecure connection");
        asked.activate();
        asked.bot().button("OK").click();

        bot.waitUntil(until(() -> permitted.get() != null, "the guard never returned"), PATIENCE_MS);
        assertEquals("a confirmed warning proceeds", Boolean.TRUE, permitted.get());
    }

    /**
     * The half of warn that matters more: <b>Cancel means no</b>.
     *
     * <p>A warning whose refusal is ignored is worse than no warning — it trains the user that the prompt is
     * decoration, and this is the only test that would notice if the dialog's answer stopped being returned.
     */
    @Test
    public void warnAbandonsTheConnectWhenTheUserDeclines() {
        AtomicReference<Boolean> permitted = answerAsync(PlaintextPolicy.WARN);

        SWTBotShell asked = bot.shell("Insecure connection");
        asked.activate();
        asked.bot().button("Cancel").click();

        bot.waitUntil(until(() -> permitted.get() != null, "the guard never returned"), PATIENCE_MS);
        assertEquals("declining the warning must abandon the connect", Boolean.FALSE, permitted.get());
    }

    /**
     * Allow opens nothing, and a safe connection opens nothing whatever the policy.
     *
     * <p>Run <b>synchronously</b> on the display thread on purpose: if either of these opened a dialog, this
     * case would block rather than fail, and a hang is the signal. The {@code @After} above is what keeps that
     * hang from becoming a tier timeout.
     */
    @Test
    public void allowAndASafeHostPromptNobody() {
        assertTrue("allow proceeds in silence",
                onUiThread((BoolResult) () -> PlaintextConnectionGuard.permitInteractive(
                        workbenchShell(), EXPOSED, false, PlaintextPolicy.ALLOW)));
        assertTrue("TLS is never at risk, so refuse has nothing to refuse",
                onUiThread((BoolResult) () -> PlaintextConnectionGuard.permitInteractive(
                        workbenchShell(), EXPOSED, true, PlaintextPolicy.REFUSE)));
        assertTrue("and neither is the local machine",
                onUiThread((BoolResult) () -> PlaintextConnectionGuard.permitInteractive(
                        workbenchShell(), "127.0.0.1", false, PlaintextPolicy.REFUSE)));
    }

    // -------------------------------------------------------------------------------------------------------------

    /** Post the guard on the display thread and come straight back, so this thread can answer its dialog. */
    private static AtomicReference<Boolean> answerAsync(PlaintextPolicy policy) {
        AtomicReference<Boolean> permitted = new AtomicReference<>();
        onUiThread((VoidResult) () -> PlatformUI.getWorkbench().getDisplay().asyncExec(() ->
                permitted.set(PlaintextConnectionGuard.permitInteractive(
                        workbenchShell(), EXPOSED, false, policy))));
        return permitted;
    }

    /**
     * Every piece of text in {@code shell}, which is where a {@code MessageDialog}'s message lives.
     *
     * <p>Walked off the shell rather than found through SWTBot, for the reason
     * {@code TheSyncConflictOpensTheMergeWizardTest} gives for the same helper: a {@code MessageDialog}'s text
     * is a {@code Label} or a {@code Text} depending on the JFace version, so a finder keyed to one of them
     * breaks on a platform bump and reads as a defect in the dialog.
     */
    private static String messageOf(SWTBotShell shell) {
        return onUiThread((Result<String>) () -> {
            StringBuilder all = new StringBuilder();
            collectText(shell.widget, all);
            return all.toString();
        });
    }

    private static void collectText(Control control, StringBuilder into) {
        if (control instanceof Label label) {
            into.append(label.getText()).append('\n');
        } else if (control instanceof Text text) {
            into.append(text.getText()).append('\n');
        }
        if (control instanceof Composite composite) {
            for (Control child : composite.getChildren()) {
                collectText(child, into);
            }
        }
    }

    private static Shell workbenchShell() {
        return PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell();
    }

    private static DefaultCondition until(java.util.function.BooleanSupplier test, String failure) {
        return new DefaultCondition() {
            @Override
            public boolean test() {
                return test.getAsBoolean();
            }

            @Override
            public String getFailureMessage() {
                return failure;
            }
        };
    }
}
