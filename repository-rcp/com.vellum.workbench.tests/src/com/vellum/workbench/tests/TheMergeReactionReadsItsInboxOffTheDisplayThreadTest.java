package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.vellum.workbench.ui.services.WorkbenchAutoUpdateReactions;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotShell;
import org.eclipse.ui.PlatformUI;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;

/**
 * {@code WorkbenchAutoUpdateReactions#openMergeWizard} reads the conflict inbox <b>off the display thread</b> and
 * opens the wizard on it.
 *
 * <h2>The last of the three "argued, not executed" claims</h2>
 * Three fixes in this campaign were committed with their threading argued from the code rather than observed: the
 * local-server reclaim, this reaction, and {@code WorkbenchConflictResolution#resolve}. The third got its test one
 * commit ago; this is the second, and it was the harder one for two concrete reasons rather than any deep
 * difficulty — it needs a real {@link ProjectSpace}, because {@code MergeDescriptions.forInbox} renders decisions
 * against the project; and it <b>blocks on a modal wizard</b>, so a test has to dismiss what it opened.
 *
 * <h2>asyncExec, and why syncExec would deadlock</h2>
 * {@code openMergeWizard} ends in {@code new WizardDialog(…).open()}, which does not return until the wizard is
 * dismissed. Driving it from {@code onUiThread} — a {@code syncExec} — would park the JUnit thread waiting for a
 * dialog that only the JUnit thread can click. So the reaction is posted with {@code asyncExec} and the test
 * stays free to drive the UI, the same shape {@code ANativeCancelStopsAbandonableWorkTest} uses for
 * {@code BackgroundWork.abandonable}.
 *
 * <p>The inbox read is awaited on a latch rather than by waiting for the wizard, because the thread it records is
 * the claim: the wizard appearing proves the reaction got that far, not where the round trip happened.
 *
 * <h2>Why the inbox is empty, and what that costs</h2>
 * An empty {@link ConflictInbox} makes {@code MergeSession.isComplete()} vacuously true, so the wizard opens with
 * Finish already enabled and no rows. That is fine for a claim about <em>which thread</em> the read happened on,
 * and it keeps the test out of the business of constructing conflicting operations. What it does not exercise is
 * {@code MergeDescriptions.forInbox} doing any real work — with no decisions there are no names to capture — so
 * this test says nothing about the cost of that rendering, which is the other thing now crossing to the worker.
 *
 * <p>Cancel rather than Finish, so nothing is applied: the gateway would refuse {@code resolveWith} by name, and
 * the documented return for a dismissed wizard is {@code false}, which is asserted.
 */
public final class TheMergeReactionReadsItsInboxOffTheDisplayThreadTest extends WorkbenchBotTest {

    private static final long PATIENCE_SECONDS = 30;

    @Test
    public void theInboxReadCrossesToAWorkerAndTheWizardOpensOnTheDisplayThread() throws InterruptedException {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());
        String projectId = GeneratedEditorOpenTest.uniqueProjectId(workspace, "merge-reaction-uitest");
        GeneratedEditorOpenTest.provisionLocalModel(workspace, projectId);
        ProjectSpaceView checkout = workspace.project(projectId).orElseThrow();
        ProjectSpace space = checkout.open(); // on the JUnit thread: model work, and what the reaction is handed

        AtomicReference<Thread> inboxReadOn = new AtomicReference<>();
        CountDownLatch inboxRead = new CountDownLatch(1);
        AtomicReference<Boolean> returned = new AtomicReference<>();
        AtomicReference<Throwable> thrown = new AtomicReference<>();

        StubSyncGateway gateway = new StubSyncGateway() {
            @Override
            public ConflictInbox conflicts() {
                inboxReadOn.set(Thread.currentThread());
                inboxRead.countDown();
                return new ConflictInbox(List.of(), List.of());
            }
        };

        onUiThread((VoidResult) () -> PlatformUI.getWorkbench().getDisplay().asyncExec(() -> {
            try {
                returned.set(new WorkbenchAutoUpdateReactions().openMergeWizard(projectId, gateway, space));
            } catch (Throwable failure) {
                thrown.set(failure);
            }
        }));

        assertTrue("the reaction never read the conflict inbox, so there is nothing to say about its thread "
                        + (thrown.get() == null ? "" : "— it failed with " + thrown.get()),
                inboxRead.await(PATIENCE_SECONDS, TimeUnit.SECONDS));

        SWTBotShell wizard = bot.shell("Merge — " + projectId);
        wizard.activate();
        bot.button("Cancel").click();
        bot.waitUntil(until(() -> returned.get() != null || thrown.get() != null,
                () -> "Cancel did not end openMergeWizard; the wizard is "
                        + (wizard.isOpen() ? "still open" : "closed")),
                PATIENCE_SECONDS * 1000);

        Thread displayThread = onUiThread((Result<Thread>) () -> PlatformUI.getWorkbench().getDisplay().getThread());
        assertNull("the reaction failed instead of opening the wizard: " + thrown.get(), thrown.get());
        assertNotNull("the inbox read recorded no thread", inboxReadOn.get());
        assertNotSame("the conflict inbox was read ON the display thread — a remote commit would freeze the "
                        + "workbench for a server round trip before the wizard it is about even appeared",
                displayThread, inboxReadOn.get());
        assertEquals("a dismissed wizard must report false, which is the seam's documented \"the user dismissed "
                        + "it (the project stays flagged)\"", Boolean.FALSE, returned.get());
    }

    /**
     * Leaves the workbench window active for the next test class: a test that opens a Shell and lets it close
     * leaves SWTBot with no active shell, and the next class's {@code bot.activeShell()} dies — measured once on
     * {@code DisconnectedActionsTest}.
     */
    @After
    public void restoreTheWorkbenchShell() {
        onUiThread((VoidResult) () -> workbenchShell().forceActive());
    }

    // ---------------------------------------------------------------------------------------------------------

    private static Shell workbenchShell() {
        return PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell();
    }

    private static DefaultCondition until(BooleanSupplier test, Supplier<String> failure) {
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
