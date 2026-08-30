package com.humanfactor.emf.repository.clientkit.merge;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.UpdatePreview;
import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.merge.MergeChoice;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.ArrayList;
import java.util.List;

/**
 * A {@link SyncGateway} that serves a fixed conflict inbox and records the per-decision choices its
 * {@code resolveWith} prompt made — the shape every policy-merge test needs, so the two that drive merges through
 * this seam ({@code PolicyMergeTest} and {@code ConflictPolicyManagerTest}) share one fake rather than each
 * keeping a copy that can drift from the interface independently.
 *
 * <p>Everything outside the conflict path throws: a test that reaches {@code commit} or {@code update} through
 * here is exercising something this double was never built to stand in for.
 */
final class RecordingSyncGateway implements SyncGateway {

    ConflictInbox inbox = new ConflictInbox(List.of(), List.of());
    UpdateResult resolveResult = new UpdateResult(UpdateResult.Status.MERGED, VersionId.of("v0"));
    boolean resolved;
    final List<MergeChoice> choices = new ArrayList<>();

    @Override
    public ConflictInbox conflicts() {
        return inbox;
    }

    @Override
    public UpdateResult resolveWith(InteractiveMergePolicy.MergeChoicePrompt prompt) {
        resolved = true;
        for (Decision decision : inbox.decisions()) {
            choices.add(prompt.choose(decision));
        }
        return resolveResult;
    }

    @Override
    public List<AbstractOperation> pendingCanonized() {
        return List.of();
    }

    @Override
    public CommitResult commit(LogMessage log) {
        throw new UnsupportedOperationException();
    }

    @Override
    public UpdatePreview previewUpdate() {
        throw new UnsupportedOperationException();
    }

    @Override
    public UpdateResult update() {
        throw new UnsupportedOperationException();
    }

    @Override
    public SyncResult sync(LogMessage log) {
        throw new UnsupportedOperationException();
    }
}
