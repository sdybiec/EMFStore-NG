package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.client.progress.ProgressSink;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.UpdatePreview;
import com.humanfactor.emf.repository.merge.MergeChoice;
import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The behavioural contract every {@link SyncGateway} must satisfy (ADR 0004 conformance TCK). This is the seam the
 * commit/update view-models and the Merge Wizard sit on, and it carries the most protocol of any gateway in the
 * kit — pending payload, commit, preview, update, locked sync, the conflict inbox, and interactive resolution.
 *
 * <p>Every case below is derived from a promise the {@link SyncGateway} javadoc already makes, not from what any
 * one implementation happens to do. Three of those promises are the kind that decay silently, because the
 * behaviour they forbid looks like success from the caller's side:
 *
 * <ul>
 *   <li>{@code previewUpdate()} is <em>advisory</em> — it must compute the incoming span without applying it, so a
 *       preview may be taken any number of times and the following {@code update()} still has the same work to do;</li>
 *   <li>a {@code CONFLICT} from {@code update()} or {@code sync()} <em>leaves the workspace untouched</em> — the
 *       pending payload must survive intact, or the caller has silently lost local work;</li>
 *   <li>{@code resolveWith} <em>aborts</em> when the prompt returns {@code null} for any decision, and an abort is
 *       also required to leave everything as it was.</li>
 * </ul>
 *
 * <p>Extend it and supply, from {@link #gateway(Scenario)}, a gateway in each named state. Requiring every
 * implementation to be able to <em>reach</em> all five states is part of the contract's value: a binding that
 * cannot produce a conflicting workspace cannot claim to implement this seam.
 */
public abstract class SyncGatewayContract {

    /** The workspace states this contract exercises. */
    protected enum Scenario {
        /** Nothing pending locally, nothing incoming from the server. */
        CLEAN,
        /** Local operations recorded and uncommitted; nothing incoming. */
        DIRTY,
        /** Nothing pending locally; the server has moved ahead. */
        STALE,
        /** Local operations recorded, and the server has moved ahead compatibly (no conflict). */
        DIRTY_AND_STALE,
        /** Local operations that contend with the incoming span — {@code update()} must report CONFLICT. */
        CONFLICTING
    }

    /** A gateway freshly built in {@code scenario}. A new instance per call: the cases mutate what they are given. */
    protected abstract SyncGateway gateway(Scenario scenario);

    /** A log message for commits the contract makes. */
    protected LogMessage log() {
        return new LogMessage("tck", Instant.ofEpochSecond(1_700), "conformance");
    }

    // ---- the project's settings ----------------------------------------------------------------------------------

    /**
     * {@link SyncGateway#projectSettings()}: none of this contract's scenarios carries a reserved settings model
     * (docs/design/reserved-settings-model.md), so every binding reports none, before an update and after one, and
     * asking changes nothing. A binding that reported settings a project does not have would make a host override
     * its user's own conflict policy with a policy nobody set.
     */
    @Test
    void aProjectWithoutSettingsReportsNoneAndAskingChangesNothing() {
        for (Scenario scenario : Scenario.values()) {
            SyncGateway gateway = gateway(scenario);
            List<AbstractOperation> before = gateway.pendingCanonized();
            assertEquals(java.util.Optional.empty(), gateway.projectSettings(), scenario + ", before an update");
            assertEquals(before, gateway.pendingCanonized(), scenario + ": asking changed the pending payload");
            gateway.update();
            assertEquals(java.util.Optional.empty(), gateway.projectSettings(), scenario + ", after an update");
        }
    }

    // ---- the pending payload -------------------------------------------------------------------------------------

    @Test
    void aCleanGatewayHasNothingPending() {
        assertTrue(gateway(Scenario.CLEAN).pendingCanonized().isEmpty());
    }

    @Test
    void aDirtyGatewayReportsItsPendingPayload() {
        List<AbstractOperation> pending = gateway(Scenario.DIRTY).pendingCanonized();
        assertFalse(pending.isEmpty(), "a dirty workspace must report the payload a commit would send");
    }

    @Test
    void thePendingPayloadIsStableAcrossReads() {
        // It is a projection of recorded state, not a queue: reading it must not consume it.
        SyncGateway gateway = gateway(Scenario.DIRTY);
        assertEquals(gateway.pendingCanonized(), gateway.pendingCanonized());
    }

    // ---- commit --------------------------------------------------------------------------------------------------

    @Test
    void committingADirtyWorkspaceClearsThePending() {
        SyncGateway gateway = gateway(Scenario.DIRTY);
        CommitResult result = gateway.commit(log());

        assertEquals(CommitResult.Status.COMMITTED, result.status());
        assertNotNull(result.newVersion(), "a committed result carries the new version");
        assertTrue(gateway.pendingCanonized().isEmpty(), "the committed operations are no longer pending");
    }

    @Test
    void committingACleanWorkspaceReportsNothingToCommit() {
        CommitResult result = gateway(Scenario.CLEAN).commit(log());
        assertEquals(CommitResult.Status.NOTHING_TO_COMMIT, result.status());
    }

    // ---- preview is advisory -------------------------------------------------------------------------------------

    @Test
    void previewOfAnUpToDateWorkspaceSaysSo() {
        assertTrue(gateway(Scenario.CLEAN).previewUpdate().isUpToDate());
    }

    @Test
    void previewReportsTheIncomingSpanWithoutApplyingIt() {
        SyncGateway gateway = gateway(Scenario.STALE);
        UpdatePreview preview = gateway.previewUpdate();

        assertFalse(preview.isUpToDate(), "a stale workspace has an incoming span to report");
        assertFalse(preview.incoming().isEmpty());

        // Advisory: the span is still there to apply, and a second preview agrees with the first.
        assertEquals(preview.incoming().size(), gateway.previewUpdate().incoming().size(),
                "preview applied the span it was only supposed to describe");
        assertEquals(UpdateResult.Status.UPDATED, gateway.update().status(),
                "update() after a preview must still have the same work to do");
    }

    @Test
    void previewDoesNotDisturbThePendingPayload() {
        SyncGateway gateway = gateway(Scenario.DIRTY_AND_STALE);
        List<AbstractOperation> before = gateway.pendingCanonized();
        gateway.previewUpdate();
        assertEquals(before, gateway.pendingCanonized(), "an advisory read must not touch local work");
    }

    // ---- update --------------------------------------------------------------------------------------------------

    @Test
    void updatingACleanCurrentWorkspaceIsUpToDate() {
        assertEquals(UpdateResult.Status.UP_TO_DATE, gateway(Scenario.CLEAN).update().status());
    }

    @Test
    void updatingAStaleWorkspaceAppliesTheIncomingSpan() {
        SyncGateway gateway = gateway(Scenario.STALE);
        UpdateResult result = gateway.update();

        assertEquals(UpdateResult.Status.UPDATED, result.status());
        assertNotNull(result.version());
        assertTrue(gateway.previewUpdate().isUpToDate(), "after updating there is nothing left incoming");
    }

    /**
     * The split lands what the single call lands.
     *
     * <p>In the contract rather than exempted, because the two members carry throwing defaults on the seam: a
     * binding that inherits them would otherwise be conformant while being unable to do the thing a host needs in
     * order to keep the fetch off its writer loop. That is the failure {@code RepositoryGateway}'s note describes
     * — a default meant for a reduced implementation, reachable by accident in a complete one — and this contract
     * is where a binding finds out.
     */
    @Test
    void fetchingAndApplyingSeparatelyLandsWhatUpdateLands() {
        SyncGateway gateway = gateway(Scenario.STALE);

        UpdateResult result = gateway.applyUpdate(gateway.fetchUpdate(), ProgressSink.NONE);

        assertEquals(UpdateResult.Status.UPDATED, result.status());
        assertNotNull(result.version());
        assertTrue(gateway.previewUpdate().isUpToDate(), "after applying there is nothing left incoming");
    }

    /** The fetch mutates nothing — the property that makes it safe off a writer loop. */
    @Test
    void fetchingAloneAppliesNothing() {
        SyncGateway gateway = gateway(Scenario.STALE);

        gateway.fetchUpdate();

        assertFalse(gateway.previewUpdate().isUpToDate(),
                "the span is still incoming after a fetch, because a fetch does not apply it");
    }

    @Test
    void aConflictingUpdateLeavesTheLocalWorkUntouched() {
        SyncGateway gateway = gateway(Scenario.CONFLICTING);
        List<AbstractOperation> before = gateway.pendingCanonized();

        UpdateResult result = gateway.update();

        assertTrue(result.isConflict(), "contending local and incoming work must be reported, not silently merged");
        assertEquals(before, gateway.pendingCanonized(),
                "a CONFLICT must leave the workspace untouched — the local payload is not the server's to discard");
    }

    // ---- the conflict inbox --------------------------------------------------------------------------------------

    @Test
    void aCleanWorkspaceHasAnEmptyConflictInbox() {
        assertTrue(gateway(Scenario.CLEAN).conflicts().decisions().isEmpty());
    }

    @Test
    void conflictsAreVisibleAfterAConflictingUpdate() {
        SyncGateway gateway = gateway(Scenario.CONFLICTING);
        gateway.update();

        ConflictInbox inbox = gateway.conflicts();
        assertFalse(inbox.decisions().isEmpty(), "the wizard is handed the decisions the CONFLICT was about");
        inbox.decisions().forEach(decision -> {
            assertFalse(decision.localOperations().isEmpty(), "every decision names its local side");
            assertFalse(decision.incomingOperations().isEmpty(), "every decision names its incoming side");
        });
    }

    // ---- interactive resolution ----------------------------------------------------------------------------------

    @Test
    void answeringEveryDecisionMerges() {
        SyncGateway gateway = gateway(Scenario.CONFLICTING);
        gateway.update();

        UpdateResult result = gateway.resolveWith(decision -> MergeChoice.ACCEPT_LOCAL);

        assertEquals(UpdateResult.Status.MERGED, result.status());
        assertTrue(gateway.conflicts().decisions().isEmpty(), "a completed session leaves no decisions outstanding");
    }

    @Test
    void answeringWithTheIncomingSideAlsoMerges() {
        SyncGateway gateway = gateway(Scenario.CONFLICTING);
        gateway.update();
        assertEquals(UpdateResult.Status.MERGED,
                gateway.resolveWith(decision -> MergeChoice.ACCEPT_INCOMING).status());
    }

    @Test
    void aPromptThatReturnsNullAbortsAndChangesNothing() {
        SyncGateway gateway = gateway(Scenario.CONFLICTING);
        gateway.update();
        List<AbstractOperation> before = gateway.pendingCanonized();

        UpdateResult result = gateway.resolveWith(decision -> null);

        assertTrue(result.isConflict(), "an abandoned session is not a merge");
        assertEquals(before, gateway.pendingCanonized(), "an aborted resolution must leave the workspace untouched");
        assertFalse(gateway.conflicts().decisions().isEmpty(), "and the decisions are still there to come back to");
    }

    // ---- locked sync ---------------------------------------------------------------------------------------------

    @Test
    void syncingADirtyCurrentWorkspaceCommitsIt() {
        SyncGateway gateway = gateway(Scenario.DIRTY);
        SyncResult result = gateway.sync(log());

        assertTrue(result.isCommitted(), "nothing incoming to take, so the unit of work is just the commit");
        assertTrue(gateway.pendingCanonized().isEmpty(), "the local work was committed, not merely applied");
    }

    @Test
    void aDirtyStaleWorkspaceMustMergeBeforeItCanUpdateOrSync() {
        // The clause a fake is most likely to get wrong, and the one measurement settled. Local work plus ANY
        // server divergence is not a fast-forward: the pending operations would have to be re-recorded against the
        // new base, which is the merge path, not the update path. So the abort-only update and sync both report
        // CONFLICT — even though the conflict inbox holds no decisions, because nothing actually contends.
        SyncGateway gateway = gateway(Scenario.DIRTY_AND_STALE);
        List<AbstractOperation> before = gateway.pendingCanonized();

        assertTrue(gateway.conflicts().decisions().isEmpty(), "the two sides do not contend");
        assertTrue(gateway.update().isConflict(), "but a dirty workspace still cannot simply take the incoming span");
        assertEquals(before, gateway.pendingCanonized(), "and the refusal leaves the local work intact");

        assertTrue(gateway.sync(log()).isConflict(), "the locked update-then-commit refuses for the same reason");
        assertEquals(before, gateway.pendingCanonized());
    }

    @Test
    void aConflictingSyncLeavesTheWorkspaceUntouched() {
        SyncGateway gateway = gateway(Scenario.CONFLICTING);
        List<AbstractOperation> before = gateway.pendingCanonized();

        SyncResult result = gateway.sync(log());

        assertTrue(result.isConflict());
        assertEquals(before, gateway.pendingCanonized(),
                "the caller updates and resolves, then syncs again — so the pending work must survive");
    }

    // ---- name resolution -----------------------------------------------------------------------------------------

    @Test
    void aBaseNameResolverIsAlwaysAvailable() {
        // The default is by-id; a production binding overrides it. Either way the view-models may call it.
        assertNotNull(gateway(Scenario.CLEAN).names(), "the change tree always has a base resolver to fall back on");
    }

    // ---- giving up -----------------------------------------------------------------------------------------------

    /**
     * Reporting a spent retry budget must not throw, for any binding.
     *
     * <p>This is thin on purpose and it is still a promise worth holding. {@code RebasingPush} calls
     * {@code recordRetriesExhausted} on the line <em>above</em> the {@code throw new SyncNotConvergedException},
     * with no {@code try} around it, because a report is a report. A binding that threw there would replace the
     * exception the caller is waiting for with a different one, and the retry budget's own diagnosis — how many
     * attempts, against which project — would be lost in favour of whatever the reporting failed with.
     *
     * <p>Both states are exercised because the counter is wired differently either side of a commit: a binding
     * may hold a {@code ClientHealth} only once it has a project to report against.
     */
    @Test
    void reportingASpentBudgetNeverThrows() {
        gateway(Scenario.CLEAN).recordRetriesExhausted("sync", 3);
        gateway(Scenario.DIRTY).recordRetriesExhausted("push", 7);
        // No assertion: the promise IS the absence of a throw, and asserting something else here would be
        // pretending to check a return value this seam deliberately does not have.
    }
}
