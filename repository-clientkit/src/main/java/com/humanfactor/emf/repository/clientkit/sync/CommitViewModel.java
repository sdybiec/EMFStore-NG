package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.client.workspace.RebasingPush;
import com.humanfactor.emf.repository.client.workspace.SyncRetry;
import com.humanfactor.emf.repository.version.VersionId;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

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

    /**
     * The optimistic alternative to {@link #sync}: try the commit first, and only ask what is incoming if the
     * server refuses it, under {@link RebasingPush}.
     *
     * <p><b>The rebase rounds the loop offers are not reachable through a default gateway, and that is measured
     * rather than assumed.</b> A round needs {@code update()} to answer anything but {@code CONFLICT}, and
     * {@code ControllerSyncGateway}'s controller detects conflicts with {@code AlwaysConflictDetection} — <em>any</em>
     * incoming change against <em>any</em> local pending change. Inside the loop both are non-empty by
     * construction, so the first stale-base refusal becomes a {@code PushConflictException} instead of a second
     * attempt. {@code TheWorkbenchSyncAgainstARealServerTest} pins both halves against a real server, and will
     * fail if a finer detection ever makes the rounds reachable — which is the notice to come back here.
     *
     * <p><b>Why a host would prefer this to {@code sync}.</b> {@code sync} is an update-then-commit inside the
     * server's lock, so it cannot interleave — and it holds that lock across two round trips. This holds no lock
     * at all: {@code commit} is lock-free. The concrete gain even without the rounds is the <em>order</em>:
     * {@code sync} updates before committing every time, so a peer's commit made it conflict even when a plain
     * commit would have landed. This tries the commit first. It is the shape the browser tier defaults to, for a reason that is not latency — committing first
     * is what makes recovery after an uncertain commit exactly-once (spec §14.3). See
     * {@code docs/design/the-workbench-sync-lock.md}.
     *
     * <p><b>Why {@code update} is a parameter and not {@code gateway::update}.</b> Because an update
     * <em>mutates the local model</em>, and a host that serialises model writes onto one thread cannot have the
     * loop do that wherever the loop happens to be running. The Vellum workbench runs this whole call on a
     * worker and marshals the apply back onto its display thread — {@code SyncGateway} offers
     * {@code fetchUpdate} / {@code applyUpdate} precisely so the round trip and the mutation can go to different
     * threads. A headless caller with no such rule passes {@link #push(String, String, VersionId)}, which uses
     * the gateway's own update.
     *
     * @param base what to answer when there was nothing pending; the gateway cannot supply it
     * @return the version the commit landed on
     * @throws com.humanfactor.emf.repository.client.workspace.PushConflictException the policy declined a merge;
     *         carries the live inbox, so an interactive host can open a merge over it instead of reporting text
     * @throws com.humanfactor.emf.repository.client.workspace.SyncNotConvergedException the budget was spent
     */
    public VersionId push(String author, String message, VersionId base, Supplier<UpdateResult> update,
                          SyncRetry retry) {
        return push(author, message, base, update, retry, Instant.now());
    }

    /** {@link #push(String, String, VersionId, Supplier, SyncRetry)} with an explicit timestamp (test-friendly). */
    public VersionId push(String author, String message, VersionId base, Supplier<UpdateResult> update,
                          SyncRetry retry, Instant timestamp) {
        Objects.requireNonNull(update, "update");
        VersionId landed = RebasingPush.run("sync", projectId, new RebasingPush.Steps() {
            @Override public CommitResult commit() {
                return gateway.commit(new LogMessage(author, timestamp, message));
            }

            @Override public UpdateResult update() {
                return update.get();
            }

            @Override public ConflictInbox conflicts() {
                return gateway.conflicts();
            }

            @Override public VersionId baseVersion() {
                return base;
            }

            @Override public void recordRetriesExhausted(String operation, int attempts) {
                gateway.recordRetriesExhausted(operation, attempts);
            }
        }, retry);
        // Recorded only once the push has landed, which is the same rule commit() and sync() follow: a message
        // the server never took is not a message the user sent. A rebase round that commits on the third attempt
        // records once, not three times, because this is outside the loop.
        history.record(message);
        return landed;
    }

    /** {@link #push(String, String, VersionId, Supplier, SyncRetry)} using the gateway's own update and budget. */
    public VersionId push(String author, String message, VersionId base) {
        return push(author, message, base, gateway::update, SyncRetry.defaults());
    }
}
