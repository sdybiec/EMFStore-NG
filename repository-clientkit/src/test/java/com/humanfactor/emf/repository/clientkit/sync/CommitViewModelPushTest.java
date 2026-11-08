package com.humanfactor.emf.repository.clientkit.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.client.workspace.PushConflictException;
import com.humanfactor.emf.repository.client.workspace.SyncNotConvergedException;
import com.humanfactor.emf.repository.client.workspace.SyncRetry;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link CommitViewModel#push}, the optimistic alternative to the locked {@code sync}.
 *
 * <h2>What this is for</h2>
 * The workbench's Sync action was the last entry on {@code display-thread-transport-calls.txt} that a fix could
 * remove, and it could not be fixed by moving the call: {@code sync} holds the project's lock across two round
 * trips, so a worker races editing and hopping the apply back holds the lock behind the event queue — which the
 * kit refuses one layer down. The way out was to stop holding a lock, which is what {@code push} does. See
 * {@code docs/design/the-workbench-sync-lock.md}.
 *
 * <p>The loop itself is {@code RebasingPush}, shared with {@code WorkspaceProject#push} rather than copied, so
 * these cases are about the behaviours this view model promises over it: which refusal updates, which only
 * waits, when the message is recorded, and what reaches an interactive caller.
 *
 * <p>{@link SyncRetry#immediateAttempts} throughout, so nothing here sleeps.
 */
class CommitViewModelPushTest {

    private static final Instant WHEN = Instant.parse("2026-11-07T10:15:30Z");
    private static final VersionId BASE = VersionId.of("v1");

    @Test
    void a_commit_that_lands_first_time_returns_its_version_and_records_the_message_once() {
        ScriptedGateway gateway = new ScriptedGateway().commits(committed("v2"));
        MessageHistory history = new MessageHistory();
        CommitViewModel vm = new CommitViewModel("p", gateway, history);

        VersionId landed = vm.push("alice", "one round", BASE, gateway::update, retries(3), WHEN);

        assertEquals(VersionId.of("v2"), landed);
        assertEquals(1, gateway.commits, "one commit attempt");
        assertEquals(0, gateway.updates, "nothing refused it, so nothing to rebase onto");
        assertEquals(List.of("one round"), history.recent());
    }

    @Test
    void a_stale_base_updates_and_re_commits_and_still_records_the_message_only_once() {
        ScriptedGateway gateway = new ScriptedGateway().commits(staleBase(), committed("v3"));
        gateway.updateResult = new UpdateResult(UpdateResult.Status.UPDATED, VersionId.of("v2"));
        MessageHistory history = new MessageHistory();
        CommitViewModel vm = new CommitViewModel("p", gateway, history);

        VersionId landed = vm.push("alice", "rebased", BASE, gateway::update, retries(3), WHEN);

        assertEquals(VersionId.of("v3"), landed);
        assertEquals(2, gateway.commits, "refused once, then landed");
        assertEquals(1, gateway.updates, "a stale base is the one refusal an update fixes");
        assertEquals(List.of("rebased"), history.recent(),
                "the message is recorded once per landed push, not once per attempt — history.record is outside "
                        + "the loop, and a user who typed one message sent one");
    }

    /**
     * The distinction the loop exists for. A commit refused because another client holds the lock is <b>not</b>
     * stale: the head has not moved, so an update is a round trip that answers UP_TO_DATE and changes nothing.
     * Only waiting helps.
     */
    @Test
    void a_lock_held_by_another_client_waits_and_re_commits_without_updating() {
        ScriptedGateway gateway = new ScriptedGateway().commits(lockedByOther(), committed("v2"));
        MessageHistory history = new MessageHistory();
        CommitViewModel vm = new CommitViewModel("p", gateway, history);

        VersionId landed = vm.push("alice", "waited", BASE, gateway::update, retries(3), WHEN);

        assertEquals(VersionId.of("v2"), landed);
        assertEquals(2, gateway.commits);
        assertEquals(0, gateway.updates,
                "updating cannot release someone else's lock, and the head has not moved — an update here is a "
                        + "wasted round trip, which is why RebasingPush branches on isLockedByOther()");
    }

    @Test
    void a_conflict_the_policy_declines_reaches_the_caller_with_the_live_inbox() {
        ScriptedGateway gateway = new ScriptedGateway().commits(staleBase());
        gateway.updateResult = new UpdateResult(UpdateResult.Status.CONFLICT, VersionId.of("v2"));
        gateway.conflictInbox = new ConflictInbox(List.of(), List.of());
        CommitViewModel vm = new CommitViewModel("p", gateway, new MessageHistory());

        PushConflictException thrown = assertThrows(PushConflictException.class,
                () -> vm.push("alice", "conflicts", BASE, gateway::update, retries(3), WHEN));

        assertSame(gateway.conflictInbox, thrown.inbox(),
                "the inbox travels on the exception so an interactive host can open a merge over it rather than "
                        + "print text — which is what lets the workbench keep the wizard as an option");
    }

    @Test
    void nothing_pending_answers_with_the_base_the_caller_supplied() {
        ScriptedGateway gateway = new ScriptedGateway()
                .commits(new CommitResult(CommitResult.Status.NOTHING_TO_COMMIT, BASE));
        CommitViewModel vm = new CommitViewModel("p", gateway, new MessageHistory());

        assertEquals(BASE, vm.push("alice", "nothing", BASE, gateway::update, retries(3), WHEN),
                "the gateway seam has no baseVersion, which is why push takes one");
    }

    @Test
    void a_head_that_keeps_moving_exhausts_the_budget_rather_than_looping_forever() {
        ScriptedGateway gateway = new ScriptedGateway(); // always stale, never lands
        gateway.commitResult = staleBase();
        gateway.updateResult = new UpdateResult(UpdateResult.Status.UPDATED, VersionId.of("v9"));
        MessageHistory history = new MessageHistory();
        CommitViewModel vm = new CommitViewModel("p", gateway, history);

        SyncNotConvergedException thrown = assertThrows(SyncNotConvergedException.class,
                () -> vm.push("alice", "never lands", BASE, gateway::update, retries(3), WHEN));

        assertEquals(3, gateway.commits, "the budget bounds the attempts");
        assertTrue(history.recent().isEmpty(),
                "a message the server never took is not a message the user sent");
        assertTrue(thrown.getMessage().contains("sync"),
                "the operation label is the verb the user invoked, not the loop's name: " + thrown.getMessage());

        // The counter an operator alerts on. This view model gave up WITHOUT reporting until
        // EveryGiveUpIsCountedTest caught it -- that guard scans for the call beside the throw, and this asserts
        // the call actually reaches a counter, which a scan cannot. Both are needed: the scan covers loops nobody
        // thought to test, this covers a report that is present and wired to nothing.
        assertEquals(1, gateway.exhaustedReports, "giving up must be counted exactly once");
        assertEquals("sync", gateway.exhaustedOperation, "named by the verb the user invoked");
        assertEquals(3, gateway.exhaustedAttempts,
                "failed immediately and failed after three attempts are different defects, so the count travels");
    }

    /**
     * The exhaustion arm that is actually reachable through a default gateway, and the one nothing covered.
     *
     * <h2>Why this case and not just the moved-head one above</h2>
     * The case above exhausts the budget on a head that keeps moving, which needs {@code update()} to answer
     * something other than {@code CONFLICT}. Through a real {@code ControllerSyncGateway} it cannot: the
     * detection is {@code AlwaysConflictDetection} and the pending is non-empty by construction inside the loop,
     * so a moved head <em>leaves</em> the loop as a {@link PushConflictException} rather than spending an
     * attempt. See §9a of {@code docs/design/the-workbench-sync-lock.md}.
     *
     * <p>So the arm that really spends a budget is this one: a lock held by another client, which waits
     * <b>without</b> updating and therefore loops. That makes this the reachable cause of every
     * {@link SyncNotConvergedException} a workbench user can actually see, and it was the one with no test.
     *
     * <h2>What it pins beyond the type</h2>
     * That the <b>cause travels</b>. {@code SyncNotConvergedException} has a {@code detail} parameter whose
     * javadoc argues for exactly this — it "separates the two ways this exception happens, which look identical
     * without it" — and {@code RebasingPush} was building a {@code SyncWait.Cause} per pause and discarding it.
     * The workbench's "still busy" dialog consequently explained the moved-head cause, which is the one that
     * cannot produce the exception. Asserting the text here is what stops that drifting back.
     */
    @Test
    void a_lock_held_for_the_whole_budget_exhausts_it_and_says_which_cause_it_was() {
        ScriptedGateway gateway = new ScriptedGateway();
        gateway.commitResult = lockedByOther(); // never lands, never updates
        CommitViewModel vm = new CommitViewModel("p", gateway, new MessageHistory());

        SyncNotConvergedException thrown = assertThrows(SyncNotConvergedException.class,
                () -> vm.push("alice", "never lands", BASE, gateway::update, retries(3), WHEN));

        assertEquals(3, gateway.commits, "the budget bounds the attempts");
        assertEquals(0, gateway.updates,
                "a held lock is not a stale base — updating cannot release someone else's lock, so this arm must "
                        + "never spend a round trip on one");
        assertTrue(thrown.getMessage().contains("the lock was held by"),
                "the give-up report must name the cause it actually gave up on, because the two causes read "
                        + "identically without it and the workbench prints this message verbatim: "
                        + thrown.getMessage());
        assertFalse(thrown.getMessage().contains("head kept moving"),
                "and it must not name the other one: a moved head converts to a conflict under the default "
                        + "detection and cannot be what spent this budget — " + thrown.getMessage());
        assertEquals(1, gateway.exhaustedReports, "giving up is still counted exactly once");
    }

    private static SyncRetry retries(int attempts) {
        return SyncRetry.immediateAttempts(attempts);
    }

    private static CommitResult committed(String version) {
        return new CommitResult(CommitResult.Status.COMMITTED, VersionId.of(version));
    }

    /** A rejection with no reason normalizes to UNKNOWN, which is not LOCKED — so the loop treats it as stale. */
    private static CommitResult staleBase() {
        return new CommitResult(CommitResult.Status.REJECTED, null, List.of(),
                CommitRejectedException.Reason.STALE_BASE);
    }

    private static CommitResult lockedByOther() {
        return new CommitResult(CommitResult.Status.REJECTED, null, List.of(),
                CommitRejectedException.Reason.LOCKED);
    }

    /** A {@link SyncGateway} whose commits are scripted in order, counting what the loop actually asked for. */
    private static final class ScriptedGateway implements SyncGateway {

        private final Deque<CommitResult> scripted = new ArrayDeque<>();
        CommitResult commitResult;
        UpdateResult updateResult = new UpdateResult(UpdateResult.Status.UP_TO_DATE, BASE);
        ConflictInbox conflictInbox = new ConflictInbox(List.of(), List.of());
        int commits;
        int updates;
        int exhaustedReports;
        String exhaustedOperation;
        int exhaustedAttempts;

        ScriptedGateway commits(CommitResult... results) {
            scripted.addAll(List.of(results));
            return this;
        }

        @Override public List<AbstractOperation> pendingCanonized() {
            return List.of();
        }

        @Override public CommitResult commit(LogMessage log) {
            commits++;
            return scripted.isEmpty() ? commitResult : scripted.poll();
        }

        @Override public UpdatePreview previewUpdate() {
            throw new UnsupportedOperationException();
        }

        @Override public UpdateResult update() {
            updates++;
            return updateResult;
        }

        @Override public com.humanfactor.emf.repository.client.SyncResults.SyncResult sync(LogMessage log) {
            throw new UnsupportedOperationException("push must not fall back to the locked sync");
        }

        @Override public ConflictInbox conflicts() {
            return conflictInbox;
        }

        @Override public void recordRetriesExhausted(String operation, int attempts) {
            exhaustedReports++;
            exhaustedOperation = operation;
            exhaustedAttempts = attempts;
        }

        @Override public UpdateResult resolveWith(InteractiveMergePolicy.MergeChoicePrompt prompt) {
            throw new UnsupportedOperationException();
        }
    }

}
