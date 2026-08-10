package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.List;

/** An in-memory {@link SyncGateway} for the commit/update view-model tests. */
final class FakeSyncGateway implements SyncGateway {

    List<AbstractOperation> pending = List.of();
    CommitResult commitResult;
    LogMessage committedLog;
    UpdatePreview preview;
    UpdateResult updateResult;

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
}
