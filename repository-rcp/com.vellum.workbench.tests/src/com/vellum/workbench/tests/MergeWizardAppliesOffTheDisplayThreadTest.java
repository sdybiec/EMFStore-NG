package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;

import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.clientkit.merge.MergeSession;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.merge.MergeChoice;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.ui.dialogs.MergeWizard;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.jface.wizard.WizardDialog;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.swtbot.swt.finder.waits.Conditions;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotShell;
import org.eclipse.ui.PlatformUI;
import org.junit.After;
import org.junit.Test;

/**
 * Pressing <b>Finish</b> in the Merge Wizard applies the merge <b>off the display thread</b>, carrying the page's
 * choices out to the worker as a value and the result back.
 *
 * <h2>Why this test exists at all</h2>
 * {@code MergeWizard#performFinish} was on {@code display-thread-transport-calls.txt} for calling
 * {@code sync.resolveWith(session.prompt())} inline, and the entry was retired by moving that call behind
 * {@code getContainer().run(true, false, …)}. A grep for {@code MergeWizard} across both test bundles and
 * {@code repository-integration-tests} returned <b>nothing</b> at that commit: the method had never been
 * executed by a test, before the change or after it. The commit said so and said the test was next. This is it.
 *
 * <h2>What is asserted</h2>
 * <ol>
 *   <li><b>Which thread the apply runs on</b> — asserted <em>not</em> to be the display's. This is
 *       {@code performFinish}'s own claim and the one the inventory entry was about.</li>
 *   <li><b>Which choice the prompt carries</b> — {@code session.prompt()} is read on the display thread because
 *       it reads the page's view state, and only its result crosses. Asserting the worker's prompt answers
 *       {@code ACCEPT_LOCAL} is what says the crossing kept its meaning.</li>
 *   <li><b>That the result came back</b> — {@code wizard.result()} must be the {@code MERGED} the gateway
 *       returned on the worker, which is the value travelling home through the array the lambda writes.</li>
 * </ol>
 *
 * <h2>Falsified</h2>
 * Replacing the body with the pre-fix {@code result = sync.resolveWith(session.prompt())} fails <b>this test and
 * only this test</b> — 103 run, 1 failure — on assertion 1. The run corroborated the freeze from a direction
 * nothing here arranged: the product's own watchdog printed <i>"UI THREAD FROZEN — unresponsive for ~8001 ms"</i>
 * with a dump naming {@code MergeWizard.performFinish} as the blocking frame.
 *
 * <h2>THE ASSERTION THAT IS NOT HERE, AND WHY IT WAS REMOVED RATHER THAN REPAIRED</h2>
 * This test first carried a fourth assertion, advertised as the one with teeth: the worker scheduled an
 * {@code asyncExec} and waited for it, so that an implementation which forked and then blocked the display
 * thread would fail where assertion 1 passed. It is gone, for two reasons that only became clear after it was
 * written, and both are worth more than the assertion was.
 *
 * <p><b>It could not be falsified.</b> {@code ModalContext} always pumps when it forks, so no edit to
 * {@code performFinish} produces fork-and-block; the injection above fails assertion 1 first and never reads it.
 * An assertion no injection can break is a claim about JFace, not about this method.
 *
 * <p><b>And it flaked, 1 run in 4.</b> The failing run took <b>0.368 s</b> against a 15-second patience, so the
 * latch did not time out — it was <em>interrupted</em>, and the probe's catch block turned that into the same
 * {@code false} a real freeze would produce. What interrupts the forked thread here is not established, and
 * guessing is what the ledger keeps warning against; what is established is that the probe cannot tell an
 * interrupt from a freeze, which makes it unfit either way.
 *
 * <p>So the no-freeze property beyond <i>"the apply is not on the display thread"</i> is <b>not asserted
 * anywhere</b>. It is JFace's to keep, and this class says so rather than implying a coverage it does not have.
 *
 * <h2>AND IT RACED ITS OWN SUBJECT, which three repeats found after it shipped</h2>
 * This test was committed green and then failed on the second of three unchanged repeats with <i>"the wizard
 * kept no result"</i> — while passing the other three assertions in that same run. That combination is the
 * diagnosis: the gateway sets {@code applyThread} and {@code choiceSeen} <b>inside</b> {@code resolveWith}, so
 * they are already true the moment the worker runs, whereas {@code result} is assigned only after
 * {@code getContainer().run} returns. {@code SWTBot}'s {@code click()} does not wait for the nested
 * {@code ModalContext} loop that {@code run} spins, so the JUnit thread was racing the display thread to the
 * finish line.
 *
 * <p>The fix is to wait for the only observable signal that {@code performFinish} returned: the dialog closing.
 * Note what that is <em>not</em> — it is not a sleep, and it is not waiting on the assertion's own subject,
 * which would turn a genuine "the result never came back" into a timeout with the same message. A wizard whose
 * {@code performFinish} returns {@code false} leaves its dialog open, so the wait fails on its own terms.
 *
 * <p>Third flake this campaign has caught by repeating a green tier, and the second in a test that had already
 * been committed. The rule stands: repeat before believing.
 *
 * <h2>The session, and why one conflict rather than none</h2>
 * {@code MergeSession.isComplete()} is vacuously true for an empty inbox, so a zero-conflict session would open
 * a wizard with Finish already enabled and never exercise {@code prompt()}'s row lookup. One resolved conflict
 * costs a line and makes assertion 2 mean something.
 *
 * <p>Requires a display ({@code xvfb-run}), like every test in this bundle.
 */
public final class MergeWizardAppliesOffTheDisplayThreadTest extends WorkbenchBotTest {

    private static final long PATIENCE_MS = 30_000;

    @Test
    public void finishAppliesTheMergeOnAWorkerAndBringsTheResultBack() {
        Decision conflict = new Decision(List.of(), List.of());
        MergeSession session = new MergeSession(new ConflictInbox(List.of(conflict), List.of()));
        session.keepAllLocal();

        AtomicReference<Thread> applyThread = new AtomicReference<>();
        AtomicReference<MergeChoice> choiceSeen = new AtomicReference<>();
        Display display = onUiThread((Result<Display>) () -> PlatformUI.getWorkbench().getDisplay());

        SyncGateway gateway = recordingGateway(prompt -> {
            applyThread.set(Thread.currentThread());
            choiceSeen.set(prompt.choose(conflict));
            return new UpdateResult(UpdateResult.Status.MERGED, VersionId.of("merged-off-the-display-thread"));
        });

        MergeWizard[] wizard = new MergeWizard[1];
        onUiThread((VoidResult) () -> {
            wizard[0] = new MergeWizard("merge-wizard-threading", session, gateway);
            WizardDialog dialog = new WizardDialog(workbenchShell(), wizard[0]);
            dialog.setBlockOnOpen(false);
            dialog.open();
        });

        SWTBotShell wizardShell = bot.shell("Merge — merge-wizard-threading");
        wizardShell.activate();
        bot.button("Finish").click();
        // WAIT FOR THE DIALOG TO CLOSE, which is the only observable signal that performFinish RETURNED.
        // SWTBot's click() does not wait for the nested ModalContext loop that getContainer().run spins, so
        // without this the test thread races the display thread: the three assertions below read state the
        // gateway sets INSIDE resolveWith (already true by then), while result is assigned after run() returns.
        // Measured, not predicted — this test shipped green and then failed on the second of three repeats with
        // "the wizard kept no result", having passed the other three assertions in the same run.
        bot.waitUntil(Conditions.shellCloses(wizardShell), PATIENCE_MS);

        assertNotNull("Finish never reached the gateway, so no merge was applied at all", applyThread.get());
        assertNotSame("the merge applied ON the display thread — the wizard froze for the length of the round "
                        + "trip, which is the freeze this fix removed",
                display.getThread(), applyThread.get());
        assertEquals("the prompt that crossed to the worker did not carry the choice made in the page",
                MergeChoice.ACCEPT_LOCAL, choiceSeen.get());
        assertNotNull("the wizard kept no result, so the value never came back from the worker", wizard[0].result());
        assertEquals("the wizard's result is not the one the gateway returned on the worker",
                UpdateResult.Status.MERGED, wizard[0].result().status());
    }

    /**
     * Leaves the workbench window active for the next test class. A test that opens a Shell and lets it close
     * leaves SWTBot with no active shell, and the next class's {@code bot.activeShell()} dies — measured once on
     * {@code DisconnectedActionsTest}, which is why every shell-opening test in this bundle ends this way.
     */
    @After
    public void restoreTheWorkbenchShell() {
        onUiThread((VoidResult) () -> workbenchShell().forceActive());
    }

    // ---------------------------------------------------------------------------------------------------------

    private static Shell workbenchShell() {
        return PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell();
    }

    /**
     * A gateway that answers {@code resolveWith} from the supplied body. Everything else refuses by name, which
     * {@link StubSyncGateway} provides: if this wizard ever starts calling another gateway method on Finish, the
     * test says which one rather than quietly tolerating it.
     */
    private static StubSyncGateway recordingGateway(
            java.util.function.Function<InteractiveMergePolicy.MergeChoicePrompt, UpdateResult> apply) {
        return new StubSyncGateway() {
            @Override
            public UpdateResult resolveWith(InteractiveMergePolicy.MergeChoicePrompt prompt) {
                return apply.apply(prompt);
            }
        };
    }

}
