package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.clientkit.sync.NameResolver;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.UpdatePreview;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.merge.MergeChoice;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;

import java.util.List;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>The self-test that gives {@link SyncGatewayContract} its authority.</b> A contract every implementation passes
 * proves nothing until it has been watched fail on one that deserves to — the same discipline
 * {@link DriftDetectionTest} applies to the projection contract and the torture harness applies to its shrinker.
 *
 * <p>The four injected defects are the realistic ones, and share a shape: each leaves the gateway's <em>return
 * values</em> correct and gets the <em>state</em> wrong. A caller sees a plausible {@code UpdateResult} every time.
 * Two of them silently destroy local work, which is the worst thing this seam can do and the least visible, since
 * the operation that lost the work is also the one that reports success.
 *
 * <p>Each is injected by delegation, at the level a caller can observe, rather than by breaking
 * {@link InMemorySyncGateway} internally — so what the contract is being asked to catch is a behavioural
 * difference, not a peculiarity of one implementation's fields.
 */
class SyncContractDriftTest {

    @Test
    void theContractCatchesAPreviewThatQuietlyApplies() {
        // "Advisory; update() is authoritative" — a preview that consumes the span leaves update() with nothing to
        // do, and the caller silently skips a merge it should have been offered.
        AssertionError failure = assertThrows(AssertionError.class,
                () -> contractOver(EagerPreview::new).previewReportsTheIncomingSpanWithoutApplyingIt());
        assertTrue(failure.getMessage().contains("still have the same work to do")
                        || failure.getMessage().contains("only supposed to describe"),
                "the failure should name the advisory promise: " + failure.getMessage());
    }

    @Test
    void theContractCatchesAnUpdateThatDiscardsLocalWorkOnConflict() {
        AssertionError failure = assertThrows(AssertionError.class,
                () -> contractOver(DiscardsPendingOnConflict::new).aConflictingUpdateLeavesTheLocalWorkUntouched(),
                "an update that loses the pending payload on CONFLICT must not pass");
        assertTrue(failure.getMessage().contains("leave the workspace untouched"), failure.getMessage());
    }

    @Test
    void theContractCatchesACommitThatDoesNotDrain() {
        // Reports COMMITTED, leaves the operations pending: the next commit sends them again.
        assertThrows(AssertionError.class,
                () -> contractOver(CommitDoesNotDrain::new).committingADirtyWorkspaceClearsThePending());
    }

    @Test
    void theContractCatchesAnAbortThatMergesAnyway() {
        // The prompt says "stop"; the gateway merges and moves the workspace regardless.
        AssertionError failure = assertThrows(AssertionError.class,
                () -> contractOver(AbortStillMerges::new).aPromptThatReturnsNullAbortsAndChangesNothing());
        assertTrue(failure.getMessage().contains("abandoned session")
                        || failure.getMessage().contains("untouched")
                        || failure.getMessage().contains("still there"),
                failure.getMessage());
    }

    /** The contract, bound to gateways wrapped by {@code defect}. */
    private static SyncGatewayContract contractOver(UnaryOperator<SyncGateway> defect) {
        return new SyncGatewayContract() {
            @Override
            protected SyncGateway gateway(Scenario scenario) {
                return defect.apply(honest(scenario));
            }
        };
    }

    private static final ModelElementId BOOK = ModelElementId.fromString("book");

    /** The same fixtures the honest conformance test uses, so only the injected defect differs. */
    private static SyncGateway honest(SyncGatewayContract.Scenario scenario) {
        InMemorySyncGateway gateway = InMemorySyncGateway.over(book());
        return switch (scenario) {
            case CLEAN -> gateway;
            case DIRTY -> gateway.record(title("orig", "local"));
            case STALE -> gateway.serverCommits(title("orig", "remote"));
            case DIRTY_AND_STALE -> gateway.record(subtitle()).serverCommits(title("orig", "remote"));
            case CONFLICTING -> gateway.record(title("orig", "local")).serverCommits(title("orig", "remote"));
        };
    }

    private static Project book() {
        InMemoryProject project = new InMemoryProject();
        ModelElement element = ModelElement.create(BOOK, "Book");
        element.setAttribute("title", "orig");
        project.addElement(element);
        return project;
    }

    private static AttributeOperation title(Object from, Object to) {
        return new AttributeOperation(BOOK, "title", from, to);
    }

    private static AttributeOperation subtitle() {
        return new AttributeOperation(BOOK, "subtitle", null, "local");
    }

    // ---- the injected defects ------------------------------------------------------------------------------------

    /** Forwards every call; subclasses break exactly one. */
    private abstract static class Delegating implements SyncGateway {
        final SyncGateway delegate;

        Delegating(SyncGateway delegate) {
            this.delegate = delegate;
        }

        @Override public List<AbstractOperation> pendingCanonized() { return delegate.pendingCanonized(); }
        @Override public NameResolver names() { return delegate.names(); }
        @Override public CommitResult commit(LogMessage log) { return delegate.commit(log); }
        @Override public UpdatePreview previewUpdate() { return delegate.previewUpdate(); }
        @Override public UpdateResult update() { return delegate.update(); }
        @Override public SyncResult sync(LogMessage log) { return delegate.sync(log); }
        @Override public ConflictInbox conflicts() { return delegate.conflicts(); }
        @Override public UpdateResult resolveWith(InteractiveMergePolicy.MergeChoicePrompt prompt) {
            return delegate.resolveWith(prompt);
        }
    }

    /** Applies the span while describing it — the advisory promise broken. */
    private static final class EagerPreview extends Delegating {
        EagerPreview(SyncGateway delegate) {
            super(delegate);
        }

        @Override
        public UpdatePreview previewUpdate() {
            UpdatePreview preview = delegate.previewUpdate();
            delegate.update(); // the defect: describing the span consumes it
            return preview;
        }
    }

    /** Loses the local payload on a CONFLICT it reports correctly. */
    private static final class DiscardsPendingOnConflict extends Delegating {
        private boolean discarded;

        DiscardsPendingOnConflict(SyncGateway delegate) {
            super(delegate);
        }

        @Override
        public UpdateResult update() {
            UpdateResult result = delegate.update();
            if (result.isConflict()) {
                discarded = true; // the defect: the caller's work is gone, and the result says nothing about it
            }
            return result;
        }

        @Override
        public List<AbstractOperation> pendingCanonized() {
            return discarded ? List.of() : delegate.pendingCanonized();
        }
    }

    /** Says COMMITTED without draining, so the same operations are sent again next time. */
    private static final class CommitDoesNotDrain extends Delegating {
        CommitDoesNotDrain(SyncGateway delegate) {
            super(delegate);
        }

        @Override
        public CommitResult commit(LogMessage log) {
            CommitResult result = delegate.commit(log);
            return result; // honest so far…
        }

        @Override
        public List<AbstractOperation> pendingCanonized() {
            // …but the pending log is rebuilt from a stale snapshot, so it never empties.
            List<AbstractOperation> live = delegate.pendingCanonized();
            return live.isEmpty() ? List.of(title("orig", "local")) : live;
        }
    }

    /** Merges anyway when the prompt asked to abort. */
    private static final class AbortStillMerges extends Delegating {
        AbortStillMerges(SyncGateway delegate) {
            super(delegate);
        }

        @Override
        public UpdateResult resolveWith(InteractiveMergePolicy.MergeChoicePrompt prompt) {
            return delegate.resolveWith(decision -> {
                MergeChoice choice = prompt.choose(decision);
                return choice == null ? MergeChoice.ACCEPT_LOCAL : choice; // the defect: "stop" reads as "keep mine"
            });
        }
    }
}
