package com.vellum.workbench.tests;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.clientkit.merge.ConflictPolicy;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.ui.services.ConflictPolicyService;
import com.vellum.workbench.ui.services.WorkbenchConflictResolution;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.ui.PlatformUI;
import org.junit.After;
import org.junit.Test;

/**
 * An automatic conflict policy applied <b>from the display thread</b> makes its round trips on a worker, and the
 * same policy applied from a worker stays there.
 *
 * <h2>The freeze this is about</h2>
 * {@code AutoUpdateReactions} is invoked after the manager marshals through its {@code UiExecutor}, which the
 * workbench binds to {@link Display#asyncExec} — so {@code AutoUpdateManager.react} runs on the display thread,
 * and {@code WorkbenchConflictResolution#resolve} used to apply a project's policy there: {@code PolicyMerge}
 * reads the conflict inbox and then calls {@code resolveWith}, two round trips, with the workbench frozen over
 * a commit somebody else made.
 *
 * <p>It is now wrapped in {@code IProgressService.busyCursorWhile}, which forks the work and keeps the display
 * thread pumping while still returning the <b>synchronous boolean</b> the seam's contract requires.
 *
 * <h2>Why BOTH directions are asserted, which is the point of this class</h2>
 * {@code resolve} has <b>two callers on two threads</b> — the realtime path arrives on the display thread, the
 * sync drain ({@code OutboxPusher}) on an injected {@code Executor} — and one signature cannot tell them apart,
 * so it asks {@link Display#getCurrent()} and takes the direct path when already off the display thread.
 *
 * <p>That branch is also why {@code WorkbenchConflictResolution#resolve} <b>stays on</b>
 * {@code display-thread-transport-calls.txt} although it is fixed: the direct arm is a real static edge to the
 * wire, and whether it only ever runs on a worker is a runtime fact the bytecode does not carry. The worker arm
 * was recorded in the ledger as <i>"reasoning about OutboxPusher rather than an observation of it"</i>. This
 * test is that observation — which is why the second method matters as much as the first.
 *
 * <h2>How the round trip is observed without a server</h2>
 * {@code resolve} takes the {@code SyncGateway} as a parameter, so a {@link StubSyncGateway} is the whole
 * harness: {@code conflicts()} records the thread it is called on, {@code resolveWith} returns {@code MERGED},
 * and every other gateway method refuses by name. The project needs an <em>automatic</em> policy or
 * {@code PolicyMerge} returns {@code DEFERRED} without touching the gateway at all — the ASK default would make
 * this test vacuous — so {@code setPolicy(KEEP_MINE)} is set up front and cleared afterwards.
 */
public final class ConflictPolicyResolutionLeavesTheDisplayThreadTest extends WorkbenchBotTest {

    private static final String PROJECT = "conflict-policy-threading-uitest";
    private static final String FROM_VERSION = "v-before-the-merge";

    @After
    public void clearThePolicyOverride() {
        ConflictPolicyService.get().clearOverride(PROJECT);
    }

    @Test
    public void appliedFromTheDisplayThreadThePolicyRunsItsRoundTripsOnAWorker() {
        ConflictPolicyService.get().setPolicy(PROJECT, ConflictPolicy.KEEP_MINE);
        AtomicReference<Thread> inboxReadOn = new AtomicReference<>();
        AtomicReference<Thread> resolveWithOn = new AtomicReference<>();

        Boolean resolved = onUiThread((Result<Boolean>) () ->
                new WorkbenchConflictResolution().resolve(
                        PROJECT, recordingGateway(inboxReadOn, resolveWithOn), FROM_VERSION));

        Thread displayThread = onUiThread((Result<Thread>) () -> PlatformUI.getWorkbench().getDisplay().getThread());
        assertNotNull("the policy never read the conflict inbox, so no round trip was made and this asserted "
                + "nothing — is " + PROJECT + "'s policy still automatic?", inboxReadOn.get());
        assertNotSame("the conflict inbox was read ON the display thread, which is the freeze this fix removed: "
                        + "a remote commit arriving would hang the workbench for a server round trip",
                displayThread, inboxReadOn.get());
        assertNotSame("the inbox read moved off the display thread but resolveWith did not — PolicyMerge makes "
                        + "TWO round trips and both have to be inside the fork",
                displayThread, resolveWithOn.get());
        assertSame("the two round trips ran on different threads, so the fork is not wrapping the whole policy "
                        + "application the way busyCursorWhile is meant to",
                inboxReadOn.get(), resolveWithOn.get());
        assertTrue("the policy did not report the merge as resolved, so the boolean the seam's contract promises "
                + "did not survive the fork", Boolean.TRUE.equals(resolved));
    }

    @Test
    public void appliedFromAWorkerThePolicyStaysOnThatWorker() {
        ConflictPolicyService.get().setPolicy(PROJECT, ConflictPolicy.KEEP_MINE);
        AtomicReference<Thread> inboxReadOn = new AtomicReference<>();
        AtomicReference<Thread> resolveWithOn = new AtomicReference<>();

        // This runs on the JUnit thread, which is not the display thread (the harness sets useUIThread=false).
        // That is the sync drain's situation: already off the display thread, nothing to marshal.
        boolean resolved = new WorkbenchConflictResolution().resolve(
                PROJECT, recordingGateway(inboxReadOn, resolveWithOn), FROM_VERSION);

        assertNotNull("the policy never read the conflict inbox", inboxReadOn.get());
        assertSame("a resolve that is ALREADY off the display thread forked anyway, which buys nothing and "
                        + "spends a thread — and busyCursorWhile cannot be called from here at all, so this "
                        + "would be a crash rather than an inefficiency",
                Thread.currentThread(), inboxReadOn.get());
        assertSame("the two round trips ran on different threads", inboxReadOn.get(), resolveWithOn.get());
        assertTrue("the policy did not report the merge as resolved", resolved);
    }

    // ---------------------------------------------------------------------------------------------------------

    /**
     * A gateway that records which thread each of {@code PolicyMerge}'s two round trips happens on. The inbox is
     * empty on purpose: the threading is the claim, and one decision would only add an audit record.
     */
    private static StubSyncGateway recordingGateway(AtomicReference<Thread> inboxReadOn,
            AtomicReference<Thread> resolveWithOn) {
        return new StubSyncGateway() {
            @Override
            public ConflictInbox conflicts() {
                inboxReadOn.set(Thread.currentThread());
                return new ConflictInbox(List.of(), List.of());
            }

            @Override
            public UpdateResult resolveWith(InteractiveMergePolicy.MergeChoicePrompt prompt) {
                resolveWithOn.set(Thread.currentThread());
                return new UpdateResult(UpdateResult.Status.MERGED, VersionId.of("v-after-the-merge"));
            }
        };
    }
}
