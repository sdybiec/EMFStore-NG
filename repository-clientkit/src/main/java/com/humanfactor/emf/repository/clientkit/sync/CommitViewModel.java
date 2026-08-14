package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Backs the Commit dialog (drill-down {@code vellum-rcp-commit-update-dialogs.md} §3, §5): previews the canonized
 * pending operations with their counts, offers previous messages, and commits with a composed
 * {@link LogMessage}. SWT-free and headless-testable over the {@link SyncGateway} seam; a successful commit
 * records its message into the MRU.
 */
public final class CommitViewModel {

    private final String projectId;
    private final SyncGateway gateway;
    private final MessageHistory history;

    public CommitViewModel(String projectId, SyncGateway gateway) {
        this(projectId, gateway, new MessageHistory());
    }

    public CommitViewModel(String projectId, SyncGateway gateway, MessageHistory history) {
        this.projectId = Objects.requireNonNull(projectId, "projectId");
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.history = Objects.requireNonNull(history, "history");
    }

    /** The operation tree + counts to render — exactly the payload commit will send. */
    public CommitPreview preview() {
        return new CommitPreview(projectId, gateway.pendingCanonized());
    }

    /** Resolves element ids to display names for the change tree, overlaying the names captured in the pending change
     * set so a locally-created or -deleted element resolves. */
    public NameResolver nameResolver() {
        return NameResolver.withCapturedElements(gateway.names(), gateway.pendingCanonized());
    }

    /** OK is enabled only when there is something to commit. */
    public boolean canCommit() {
        return !gateway.pendingCanonized().isEmpty();
    }

    /** Prior log messages, most-recent first, for the Previous-messages combo. */
    public List<String> previousMessages() {
        return history.recent();
    }

    /** Commit with the system clock. */
    public CommitResult commit(String author, String message) {
        return commit(author, message, Instant.now());
    }

    /** Commit with an explicit timestamp (test-friendly); records the message on success. */
    public CommitResult commit(String author, String message, Instant timestamp) {
        CommitResult result = gateway.commit(new LogMessage(author, timestamp, message));
        if (result.isCommitted()) {
            history.record(message);
        }
        return result;
    }

    /**
     * Sync (locked update-then-commit as one unit of work; spec §7.3) with the system clock. The server holds a lock
     * across the update and commit so they cannot interleave with another client's sync.
     */
    public SyncResult sync(String author, String message) {
        return sync(author, message, Instant.now());
    }

    /** Sync with an explicit timestamp (test-friendly); records the message unless the sync hit a conflict. */
    public SyncResult sync(String author, String message, Instant timestamp) {
        SyncResult result = gateway.sync(new LogMessage(author, timestamp, message));
        if (!result.isConflict()) {
            history.record(message);
        }
        return result;
    }
}
