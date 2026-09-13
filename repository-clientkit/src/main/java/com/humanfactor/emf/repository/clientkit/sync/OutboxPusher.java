package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.host.UiExecutor;
import com.humanfactor.emf.repository.clientkit.realtime.ConflictResolution;
import com.humanfactor.emf.repository.client.workspace.SyncRetry;
import com.humanfactor.emf.repository.client.workspace.SyncWait;
import com.humanfactor.emf.repository.clientkit.sync.SyncEngine.PushOutcome;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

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

    /**
     * How the pusher gets a {@link SyncGateway} for a project — the seam a test substitutes.
     *
     * <p>It exists because the rebase round below could not otherwise be tested at all. The pusher built its
     * {@code ControllerSyncGateway} inline from a {@link RepositoryHttpClient}, so reaching the rejected-recommit
     * branch needed a live server and two clients racing — which is why that branch shipped with its outcome
     * miscategorized and no test noticed.
     */
    @FunctionalInterface
    interface Gateways {
        SyncGateway of(RepositoryHttpClient client, ProjectSpace space);
    }

    /**
     * How long the drain keeps rebasing against a moving head before requeueing.
     *
     * <p>Shorter than {@link SyncRetry#defaults} on purpose. This is not a user waiting on a save; it is a
     * background drain that walks every queued project in turn, so a long budget spent on one contended project
     * delays all the others. Exhausting it costs nothing but a delay — the push stays in the outbox and the next
     * reconnect or heartbeat retries it — which makes yielding early the cheaper mistake.
     */
    private static final SyncRetry DEFAULT_RETRY = SyncRetry.defaults().withDeadline(Duration.ofSeconds(10));

    private final ProjectSource source;
    private final ConflictResolution conflicts;
    private final UiExecutor ui;
    private final Gateways gateways;
    private final SyncRetry retry;

    public OutboxPusher(ProjectSource source, ConflictResolution conflicts, UiExecutor ui) {
        this(source, conflicts, ui, ControllerSyncGateway::new, DEFAULT_RETRY);
    }

    OutboxPusher(ProjectSource source, ConflictResolution conflicts, UiExecutor ui, Gateways gateways,
            SyncRetry retry) {
        this.source = Objects.requireNonNull(source, "source");
        this.conflicts = Objects.requireNonNull(conflicts, "conflicts");
        this.ui = Objects.requireNonNull(ui, "ui");
        this.gateways = Objects.requireNonNull(gateways, "gateways");
        this.retry = Objects.requireNonNull(retry, "retry");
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
            SyncGateway gateway = gateways.of(client, space);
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
     * headlessly, and re-commits the kept local change — repeating that round while the head keeps moving.
     *
     * <h2>Why this is a loop, and what it used to report instead</h2>
     * The round used to run exactly once, and a rejected re-commit was reported as {@link PushOutcome#CONFLICT}.
     * That is a different event wearing a conflict's name. A re-commit is rejected when the head moved <em>again</em>
     * between our update and our commit — we lost a race with another client, and nobody's edits conflict with
     * ours. The cost of the mislabel was not cosmetic: {@code SyncEngine} treats {@code CONFLICT} as "cannot proceed
     * unattended", so it <b>drops the push from the outbox</b> and marks the project conflicted. A user who merely
     * lost a race therefore had their queued commit taken out of the retry queue and was sent to the Merge Wizard
     * to resolve a merge that does not exist. The narrower the race, the likelier this was: it needs another client
     * to land in the window between our update and our commit, which is exactly the window that shrinks under a
     * fast server and so shows up as a rare, unreproducible "phantom conflict".
     *
     * <h2>Where the waiting happens</h2>
     * Outside {@link UiExecutor#sync}, deliberately. A GUI host binds that seam to its writer loop — the RCP
     * workbench binds SWT's {@code Display} — so a backoff taken inside the round would block the UI thread for the
     * length of every retry. Each round hops onto the loop for the model mutation and comes straight back off; the
     * wait is spent on the drain thread.
     */
    private PushOutcome resolveThenRecommit(SyncGateway gateway, String projectId, ProjectSpace space,
            String author, String message) {
        if (!conflicts.isAutomatic(projectId)) {
            return PushOutcome.CONFLICT; // ASK — hand the rejection to the user to update/merge
        }
        SyncRetry.Budget budget = retry.begin();
        while (budget.mayAttempt()) {
            budget.attempted();
            Optional<PushOutcome> settled = ui.sync(() -> oneRound(gateway, projectId, space, author, message));
            if (settled.isPresent()) {
                return settled.get();
            }
            if (!budget.pause(SyncWait.Cause.headMoved("drain", projectId))) {
                return PushOutcome.FAILED; // interrupted (shutting down) — keep it queued rather than losing it
            }
        }
        // Out of budget against a head that keeps moving. Not a conflict and not a failure to reach the server:
        // the work is intact and still ours, so it stays in the outbox for the next drain.
        return PushOutcome.FAILED;
    }

    /**
     * One update-then-recommit round, run on the writer loop.
     *
     * @return the outcome to report, or empty when the re-commit lost a race and the round should be repeated
     *         against the new head
     */
    private Optional<PushOutcome> oneRound(SyncGateway gateway, String projectId, ProjectSpace space,
            String author, String message) {
        String base = space.baseVersion().value(); // the version the merge audit records moving from
        UpdateResult update = gateway.update();
        if (update.isConflict() && !conflicts.resolve(projectId, gateway, base)) {
            return Optional.of(PushOutcome.CONFLICT); // a real merge conflict: the policy declined / merge aborted
        }
        // The workspace now sits on the server head with our kept local ops rerecorded on top — re-commit them.
        CommitViewModel recommit = new CommitViewModel(projectId, gateway);
        if (!recommit.canCommit()) {
            return Optional.of(PushOutcome.NOTHING_TO_PUSH); // the merge subsumed our change (Keep-theirs took it)
        }
        CommitResult result = recommit.commit(author, message);
        return switch (result.status()) {
            case COMMITTED -> Optional.of(PushOutcome.PUSHED);
            case NOTHING_TO_COMMIT -> Optional.of(PushOutcome.NOTHING_TO_PUSH);
            // Lost the race. Rebase onto the new head and try again — the durable commit token keeps the retry
            // exactly-once, so repeating the round cannot double-apply what may already have landed.
            case REJECTED -> Optional.empty();
            // The pre-commit conformance gate refused the workspace (ADR 0013). Not a merge conflict, and no
            // amount of rebasing fixes it — a human must repair the violations. CONFLICT is the only outcome that
            // routes it to a human, so it is reported as one; it is unreachable from this pusher today, which
            // installs no validator on its gateway, and it is spelled out rather than left to a default so that
            // wiring one in later is a visible decision instead of a silent mislabel.
            case INVALID -> Optional.of(PushOutcome.CONFLICT);
        };
    }
}
