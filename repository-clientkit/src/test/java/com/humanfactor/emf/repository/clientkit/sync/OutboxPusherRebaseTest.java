package com.humanfactor.emf.repository.clientkit.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.client.workspace.SyncRetry;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.host.DirectUiExecutor;
import com.humanfactor.emf.repository.clientkit.realtime.ConflictResolution;
import com.humanfactor.emf.repository.clientkit.sync.SyncEngine.PushOutcome;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.VersionId;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The offline outbox drain tells losing a race apart from a genuine merge conflict.
 *
 * <h2>What went wrong, and why nothing caught it</h2>
 * {@code OutboxPusher} ran its update-then-recommit round exactly once and reported a rejected re-commit as
 * {@link PushOutcome#CONFLICT}. A re-commit is rejected when the head moves <em>again</em> in the window between
 * our update and our commit — another client landed first and nobody's edits conflict with ours. Reporting that as
 * a conflict is not a labelling nicety: {@code SyncEngine} takes a {@code CONFLICT} <b>out of the outbox</b> and
 * marks the project conflicted, so a user who merely lost a race lost their place in the retry queue and was sent
 * to the Merge Wizard to resolve a merge that does not exist.
 *
 * <p>It survived because the branch was unreachable from a test. The pusher built its {@code ControllerSyncGateway}
 * inline out of a {@link RepositoryHttpClient}, so provoking the branch needed a live server plus two clients
 * racing a window that shrinks as the server gets faster. That is also why it would have been reported from the
 * field as a rare, unreproducible "phantom conflict". The {@code Gateways} seam exists so the sequence can simply
 * be stated.
 */
class OutboxPusherRebaseTest {

    private static final ModelElementId WIDGET = ModelElementId.fromString("w");
    private static final String PROJECT = "Widgets";

    /**
     * A gateway that replays a scripted sequence of commit outcomes.
     *
     * <p>Scripted rather than modelled: the point is to pin what the pusher does with each answer, and a fake that
     * reimplemented head-tracking would be asserting its own arithmetic.
     */
    private static final class ScriptedGateway implements SyncGateway {
        private final Deque<CommitResult> commits = new ArrayDeque<>();
        private final Deque<UpdateResult> updates = new ArrayDeque<>();
        private final List<String> calls = new ArrayList<>();
        private boolean pending = true;

        ScriptedGateway commits(CommitResult... results) {
            for (CommitResult r : results) {
                commits.add(r);
            }
            return this;
        }

        ScriptedGateway updates(UpdateResult... results) {
            for (UpdateResult r : results) {
                updates.add(r);
            }
            return this;
        }

        @Override public List<AbstractOperation> pendingCanonized() {
            return pending
                    ? List.of(new AttributeOperation(WIDGET, "name", null, "v"))
                    : List.of();
        }

        @Override public CommitResult commit(LogMessage log) {
            calls.add("commit");
            if (commits.isEmpty()) {
                throw new IllegalStateException("commit called more times than the script allows: " + calls);
            }
            return commits.removeFirst();
        }

        @Override public UpdateResult update() {
            calls.add("update");
            return updates.isEmpty() ? upToDate() : updates.removeFirst();
        }

        @Override public UpdatePreview previewUpdate() {
            return new UpdatePreview(VersionId.of("v1"), VersionId.of("v1"), List.of(), 0);
        }

        @Override public SyncResult sync(LogMessage log) {
            throw new UnsupportedOperationException("the outbox drain never takes the locked path");
        }

        @Override public SyncResult sync(LogMessage log, HeadlessMergePolicy policy) {
            throw new UnsupportedOperationException("the outbox drain never takes the locked path");
        }

        @Override public ConflictInbox conflicts() {
            throw new UnsupportedOperationException();
        }

        @Override public UpdateResult resolveWith(InteractiveMergePolicy.MergeChoicePrompt prompt) {
            throw new UnsupportedOperationException();
        }

        int commitCount() {
            return (int) calls.stream().filter("commit"::equals).count();
        }

        int updateCount() {
            return (int) calls.stream().filter("update"::equals).count();
        }
    }

    // SyncResults' static factories are package-private to the client module, so these build the records directly.

    private static UpdateResult upToDate() {
        return new UpdateResult(UpdateResult.Status.UP_TO_DATE, VersionId.of("v1"));
    }

    private static UpdateResult updated() {
        return new UpdateResult(UpdateResult.Status.UPDATED, VersionId.of("v2"));
    }

    private static UpdateResult conflicted() {
        return new UpdateResult(UpdateResult.Status.CONFLICT, VersionId.of("v2"));
    }

    private static CommitResult rejected() {
        return new CommitResult(CommitResult.Status.REJECTED, null);
    }

    private static CommitResult committed() {
        return new CommitResult(CommitResult.Status.COMMITTED, VersionId.of("v3"));
    }

    /** An automatic policy — the drain resolves headlessly rather than deferring to the user. */
    private static ConflictResolution automatic(boolean resolves) {
        return new ConflictResolution() {
            @Override public boolean isAutomatic(String projectId) {
                return true;
            }
            @Override public boolean resolve(String projectId, SyncGateway sync, String fromVersion) {
                return resolves;
            }
        };
    }

    /** A pusher over a real workspace node, with the gateway scripted and the backoff instant. */
    private static OutboxPusher pusher(Path root, ScriptedGateway gateway, ConflictResolution conflicts) {
        WorkspaceView model = WorkspaceView.atRoot(root);
        model.restore();
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(WIDGET, "Widget"));
        ProjectSpaceView node = model.checkout(PROJECT, PROJECT,
                new CheckoutResult(project, VersionId.of("v1"), "trunk"), new ServerRef("srv"));

        OutboxPusher.ProjectSource source = new OutboxPusher.ProjectSource() {
            @Override public RepositoryHttpClient client() {
                return new RepositoryHttpClient(URI.create("http://localhost:1"), HttpClient.newHttpClient());
            }
            @Override public ProjectSpaceView project(String projectId) {
                return PROJECT.equals(projectId) ? node : null;
            }
            @Override public String author() {
                return "alice";
            }
        };
        // The sleeper is replaced so the schedule is asserted rather than endured; the budget still bounds attempts.
        SyncRetry instant = SyncRetry.defaults()
                .withDeadline(Duration.ofSeconds(10))
                .withSleeper(delay -> { });
        return new OutboxPusher(source, conflicts, new DirectUiExecutor(), (c, s) -> gateway, instant);
    }

    /**
     * Losing the race on the re-commit is retried, not reported as a conflict.
     *
     * <p>The sequence: the drain commit is rejected (the branch moved while offline), the update lands cleanly, the
     * re-commit is rejected <em>again</em> — another client got in first — and the next round lands. There is no
     * conflict anywhere in that story, and the push must end as {@link PushOutcome#PUSHED}.
     */
    @Test
    void aRecommitThatLosesTheRaceIsRebasedAgainRatherThanCalledAConflict(@TempDir Path root) {
        ScriptedGateway gateway = new ScriptedGateway()
                .commits(rejected(), rejected(), committed())
                .updates(updated(), updated());

        PushOutcome outcome = pusher(root, gateway, automatic(true)).push(PROJECT, "offline edit");

        assertEquals(PushOutcome.PUSHED, outcome,
                "a re-commit rejected because another client landed first is a lost race, not a merge conflict. "
                        + "Reporting CONFLICT here takes the push out of the outbox and sends the user to resolve a "
                        + "merge that does not exist");
        assertEquals(3, gateway.commitCount(), "the round should have been repeated against the new head");
        assertEquals(2, gateway.updateCount(), "each retry must re-update, or it just re-sends a stale base");
    }

    /**
     * A genuine merge conflict the policy declines still stops and asks for a human.
     *
     * <p>The anti-vacuity control: without it the test above would pass with the outcome hard-wired to PUSHED, and
     * the fix would have replaced one miscategorization with its mirror image — retrying forever through a real
     * conflict that no amount of rebasing can settle.
     */
    @Test
    void anUnresolvedMergeConflictStillStopsForTheUser(@TempDir Path root) {
        ScriptedGateway gateway = new ScriptedGateway()
                .commits(rejected())
                .updates(conflicted());

        PushOutcome outcome = pusher(root, gateway, automatic(false)).push(PROJECT, "offline edit");

        assertEquals(PushOutcome.CONFLICT, outcome,
                "an update that conflicts and a policy that declines to resolve is the case CONFLICT exists for");
        assertEquals(1, gateway.commitCount(), "a declined merge must not be retried — rebasing cannot settle it");
    }

    /**
     * Losing the race until the budget runs out keeps the push queued instead of discarding it.
     *
     * <p>{@code FAILED} rather than {@code CONFLICT} is the whole point: {@code SyncEngine} leaves a FAILED push in
     * the outbox for the next reconnect, and removes a CONFLICT one. Under sustained contention the work is intact
     * and still the user's — it needs time, not a merge.
     */
    @Test
    void exhaustingTheRebaseBudgetKeepsTheWorkQueued(@TempDir Path root) {
        ScriptedGateway gateway = new ScriptedGateway();
        for (int i = 0; i < 500; i++) {
            gateway.commits(rejected());
            gateway.updates(updated());
        }

        // A budget of one attempt: the drain commit is rejected, one rebase round is spent, and it gives up.
        WorkspaceView model = WorkspaceView.atRoot(root);
        model.restore();
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(WIDGET, "Widget"));
        ProjectSpaceView node = model.checkout(PROJECT, PROJECT,
                new CheckoutResult(project, VersionId.of("v1"), "trunk"), new ServerRef("srv"));
        OutboxPusher.ProjectSource source = new OutboxPusher.ProjectSource() {
            @Override public RepositoryHttpClient client() {
                return new RepositoryHttpClient(URI.create("http://localhost:1"), HttpClient.newHttpClient());
            }
            @Override public ProjectSpaceView project(String projectId) {
                return node;
            }
            @Override public String author() {
                return "alice";
            }
        };
        OutboxPusher pusher = new OutboxPusher(source, automatic(true), new DirectUiExecutor(),
                (c, s) -> gateway, SyncRetry.immediateAttempts(3));

        assertEquals(PushOutcome.FAILED, pusher.push(PROJECT, "offline edit"),
                "sustained contention must leave the push in the outbox for the next drain, not take it out and "
                        + "demand a merge that does not exist");
        assertTrue(gateway.commitCount() > 1, "the budget should have been spent rebasing, not abandoned at once");
    }
}
