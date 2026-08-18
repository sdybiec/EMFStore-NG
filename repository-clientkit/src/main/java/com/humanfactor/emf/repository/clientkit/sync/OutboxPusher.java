package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.host.UiExecutor;
import com.humanfactor.emf.repository.clientkit.realtime.ConflictResolution;
import com.humanfactor.emf.repository.clientkit.sync.SyncEngine.PushOutcome;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;

import java.util.Objects;

/**
 * The headless {@link SyncEngine.Pusher} — the offline outbox's retry of a project's queued commit (ADR&nbsp;0006
 * Phase&nbsp;3; ADR&nbsp;0011). Relocated out of the RCP so the SDK owns the retry policy: it never invents a commit —
 * it retries the exact commit the user requested while offline (the same log message), and the durable, write-ahead
 * commit token de-duplicates it exactly-once.
 *
 * <p>A rejected commit (the branch moved on while offline) is handed to the project's {@link ConflictResolution}: an
 * automatic policy updates onto the server head, resolves any hard conflict headlessly, and re-commits the kept local
 * change; the default ASK leaves it {@link PushOutcome#CONFLICT} for the user to merge. The update mutates the project
 * model and fetches from the server, so — like the realtime auto-updater — it runs through the {@link UiExecutor} to
 * serialize with editing. The host supplies the current connection, project lookup, and author through a
 * {@link ProjectSource}.
 */
public final class OutboxPusher implements SyncEngine.Pusher {

    /** What the pusher needs from the host each retry: the live connection, the project, and the committing user. */
    public interface ProjectSource {
        /** The current connection's transport client, or {@code null} when disconnected. */
        RepositoryHttpClient client();

        /** The workspace node for {@code projectId}, or {@code null} if it is not in the workspace. */
        ProjectSpaceView project(String projectId);

        /** The username to attribute the retried commit to (empty string if unknown). */
        String author();
    }

    private final ProjectSource source;
    private final ConflictResolution conflicts;
    private final UiExecutor ui;

    public OutboxPusher(ProjectSource source, ConflictResolution conflicts, UiExecutor ui) {
        this.source = Objects.requireNonNull(source, "source");
        this.conflicts = Objects.requireNonNull(conflicts, "conflicts");
        this.ui = Objects.requireNonNull(ui, "ui");
    }

    @Override
    public PushOutcome push(String projectId, String message) {
        RepositoryHttpClient client = source.client();
        if (client == null) {
            return PushOutcome.FAILED; // disconnected — keep it queued for the next reconnect
        }
        ProjectSpaceView node = source.project(projectId);
        if (node == null || !node.state().isOnServer()) {
            return PushOutcome.NOTHING_TO_PUSH;
        }
        try {
            ProjectSpace space = node.open();
            ControllerSyncGateway gateway = new ControllerSyncGateway(client, space);
            CommitViewModel commit = new CommitViewModel(projectId, gateway);
            if (!commit.canCommit()) {
                return PushOutcome.NOTHING_TO_PUSH;
            }
            String author = source.author();
            CommitResult result = commit.commit(author, message);
            if (result.isCommitted()) {
                return PushOutcome.PUSHED;
            }
            if (result.status() == CommitResult.Status.NOTHING_TO_COMMIT) {
                return PushOutcome.NOTHING_TO_PUSH;
            }
            // REJECTED — the branch moved on while we were offline. Apply the project's conflict policy.
            return resolveThenRecommit(gateway, projectId, space, author, message);
        } catch (RuntimeException pushFailed) {
            return PushOutcome.FAILED; // e.g. still offline — the engine keeps it queued for the next reconnect
        }
    }

    /**
     * On a rejected drain commit, apply the project's policy: an ASK project defers to the user (returns
     * {@link PushOutcome#CONFLICT}); an automatic policy updates onto the server head, resolves any hard conflict
     * headlessly, and re-commits the kept local change. The update mutates the project model and fetches from the
     * server, so it runs through the {@link UiExecutor} to serialize with editing.
     */
    private PushOutcome resolveThenRecommit(ControllerSyncGateway gateway, String projectId, ProjectSpace space,
            String author, String message) {
        if (!conflicts.isAutomatic(projectId)) {
            return PushOutcome.CONFLICT; // ASK — hand the rejection to the user to update/merge
        }
        return ui.sync(() -> {
            String base = space.baseVersion().value(); // the version the merge audit records moving from
            UpdateResult update = gateway.update();
            if (update.isConflict() && !conflicts.resolve(projectId, gateway, base)) {
                return PushOutcome.CONFLICT; // the policy declined / merge aborted → the user resolves it
            }
            // The workspace now sits on the server head with our kept local ops rerecorded on top — re-commit them.
            CommitViewModel recommit = new CommitViewModel(projectId, gateway);
            if (!recommit.canCommit()) {
                return PushOutcome.NOTHING_TO_PUSH; // the merge subsumed our change (e.g. Keep-theirs took it all)
            }
            CommitResult result = recommit.commit(author, message);
            if (result.isCommitted()) {
                return PushOutcome.PUSHED;
            }
            return result.status() == CommitResult.Status.NOTHING_TO_COMMIT
                    ? PushOutcome.NOTHING_TO_PUSH
                    : PushOutcome.CONFLICT;
        });
    }
}
