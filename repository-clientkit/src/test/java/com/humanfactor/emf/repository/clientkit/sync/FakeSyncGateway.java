package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.merge.MergeChoice;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** An in-memory {@link SyncGateway} for the commit/update view-model tests. */
final class FakeSyncGateway implements SyncGateway {

    List<AbstractOperation> pending = List.of();
    CommitResult commitResult;
    LogMessage committedLog;
    UpdatePreview preview;
    UpdateResult updateResult;
    ConflictInbox conflictInbox = new ConflictInbox(List.of(), List.of());
    UpdateResult resolveResult;
    final Map<Decision, MergeChoice> resolvedChoices = new LinkedHashMap<>();

    @Override
    public List<AbstractOperation> pendingCanonized() {
        return pending;
    }

    @Override
    public CommitResult commit(LogMessage log) {
        this.committedLog = log;
        return commitResult;
    }

    @Override
    public UpdatePreview previewUpdate() {
        return preview;
    }

    @Override
    public UpdateResult update() {
        return updateResult;
    }

    @Override
    public ConflictInbox conflicts() {
        return conflictInbox;
    }

    @Override
    public UpdateResult resolveWith(InteractiveMergePolicy.MergeChoicePrompt prompt) {
        for (Decision decision : conflictInbox.decisions()) {
            resolvedChoices.put(decision, prompt.choose(decision));
        }
        return resolveResult;
    }
}
