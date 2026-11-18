package com.humanfactor.emf.repository.it.client.workspace;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.cli.LocalServer;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.host.DirectUiExecutor;
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdateManager;
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdateReactions;
import com.humanfactor.emf.repository.clientkit.realtime.ConflictResolution;
import com.humanfactor.emf.repository.clientkit.realtime.ConflictStatus;
import com.humanfactor.emf.repository.clientkit.realtime.UpdateAdmission;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>When a remote commit lands, the auto-update manager asks the host to bring its open editors along.</b>
 *
 * <p>This is the half of live update that sits in the kit. The manager applies the remote commit to the watched
 * project's space and then calls {@link AutoUpdateReactions#reloadEditors} so the host can bring its editors along.
 * Whether the editors then follow is the host's business, and in the workbench they do not always: that is slice 0 of
 * the shared-model work ({@code ARemoteCommitReachesTheOpenEditorTest} in the workbench tests). But until this test,
 * <b>no test anywhere called {@code reloadEditors}</b> or asserted that the manager does; the name appeared only in
 * the published-API listing. A manager that stopped asking would have left every editor stale with every test green.
 *
 * <p>Driven end to end over the real path: a {@link LocalServer} with notifications, the manager's own watch (an
 * {@code AutoUpdater} over the SSE notifier) on a project checked out into a real {@link WorkspaceView}, and a second
 * client committing over HTTP. The manager is the production class with headless bindings; only the reactions and
 * the conflict status are recorders.
 *
 * <p>What the editors are asked to do is pinned for both outcomes that change what an editor should show: an
 * applied update, and a conflict. A deferred update applies nothing and asks nothing; it is not covered here.
 */
class AnAppliedUpdateAsksTheEditorsToFollowTest {

    private static final String PROJECT = "followed";
    private static final ModelElementId DOC = ModelElementId.fromString("doc-1");
    private static final long PATIENCE_MILLIS = 15_000;

    @TempDir
    Path workspaceRoot;

    @Test
    void anAppliedUpdateRefreshesTheViewsAndThenAsksTheEditorsToReload() {
        try (LocalServer server = LocalServer.inMemory().withUser("ada", "pw").start()) {
            try (Follower bob = follow(server); AutoUpdateManager manager = bob.manager()) {
                VersionId committed = commitTitleAsAda(server, "ada's title");

                awaitUntil(() -> bob.reactions.calls().contains("reloadEditors:" + PROJECT),
                        () -> "the manager never asked the editors to reload; it asked " + bob.reactions.calls());
                assertEquals(List.of("refreshViews", "reloadEditors:" + PROJECT), bob.reactions.calls(),
                        "an applied update refreshes the views, then asks the open editors to follow, once each");
                assertEquals(List.of("clearConflicted:" + PROJECT), bob.status.calls(),
                        "a clean update clears any conflict badge and marks none");

                // What the editors are being asked to follow: the update is in the space, and nothing was recorded.
                ProjectSpace space = bob.node.open();
                assertEquals(committed, space.baseVersion(), "the space advanced to ada's commit");
                assertEquals("ada's title", space.project().element(DOC).getAttribute("title"));
                assertTrue(space.pendingOperations().isEmpty(), "applying a remote commit records nothing locally");
            }
        }
    }

    @Test
    void aConflictOffersTheMergeAndStillAsksTheEditorsToReload() {
        try (LocalServer server = LocalServer.inMemory().withUser("ada", "pw").start()) {
            try (Follower bob = follow(server)) {
                // Bob edits the same attribute ada will, before the watch starts: a hard conflict when ada commits.
                ProjectSpace space = bob.node.open();
                ApiChangeRecorder local = new ApiChangeRecorder();
                local.install(space);
                local.setAttribute(DOC, "title", "bob's title");
                VersionId base = space.baseVersion();

                try (AutoUpdateManager manager = bob.manager()) {
                    commitTitleAsAda(server, "ada's title");

                    awaitUntil(() -> bob.reactions.calls().contains("reloadEditors:" + PROJECT),
                            () -> "the manager never asked the editors to reload; it asked " + bob.reactions.calls());
                    assertEquals(List.of("openMergeWizard:" + PROJECT, "refreshViews", "reloadEditors:" + PROJECT),
                            bob.reactions.calls(), "a conflict offers the merge, then refreshes and asks the editors to "
                                    + "follow whatever the merge left");
                    assertEquals(List.of("markConflicted:" + PROJECT), bob.status.calls(),
                            "a merge the user declined leaves the project badged as conflicted");

                    // Declined, so nothing moved: the base and bob's own edit are as they were.
                    assertEquals(base, space.baseVersion(), "a declined merge does not advance the base");
                    assertEquals("bob's title", space.project().element(DOC).getAttribute("title"));
                    assertEquals(1, space.pendingOperations().size(), "bob's own edit is still the one pending");
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------

    /** Bob: a real workspace with the project checked out, and a manager over it that is already watching. */
    private Follower follow(LocalServer server) {
        RepositoryHttpClient ada = server.login("ada", "pw");
        InMemoryProject seed = new InMemoryProject();
        InMemoryModelElement doc = new InMemoryModelElement(DOC, "Doc");
        doc.setAttribute("title", "v0");
        seed.addElement(doc);
        ada.share(PROJECT, seed, new LogMessage("ada", Instant.now(), "share"));

        RepositoryHttpClient bob = server.login("ada", "pw");
        WorkspaceView workspace = WorkspaceView.atRoot(workspaceRoot);
        workspace.restore();
        CheckoutResult checkout = bob.checkout(PROJECT, Branch.DEFAULT);
        ProjectSpaceView node = workspace.checkout(PROJECT, PROJECT, checkout, new ServerRef("local"));
        return new Follower(bob, workspace, node, new RecordingReactions(), new RecordingStatus());
    }

    private record Follower(RepositoryHttpClient client, WorkspaceView workspace, ProjectSpaceView node,
                            RecordingReactions reactions, RecordingStatus status) implements AutoCloseable {

        /** Closes the space, and with it the pending log the workspace opened. */
        @Override
        public void close() {
            node.close();
        }

        /**
         * The production manager over this workspace, watching before it is returned. An {@code AutoUpdater} does
         * not catch up on commits made before it subscribed, so a commit made earlier would simply never arrive.
         */
        AutoUpdateManager manager() {
            AutoUpdateManager manager = new AutoUpdateManager(
                    () -> new AutoUpdateManager.World(client, workspace.projects(), UpdateAdmission.applyImmediately()),
                    new DirectUiExecutor(), reactions, ConflictResolution.manual(), status);
            manager.resync();
            awaitUntil(() -> manager.isWatching(PROJECT), () -> "the manager never started watching " + PROJECT);
            return manager;
        }
    }

    /** Ada, a second client, retitles the document over HTTP. Returns the version she committed. */
    private static VersionId commitTitleAsAda(LocalServer server, String title) {
        RepositoryHttpClient ada = server.login("ada", "pw");
        CheckoutResult checkout = ada.checkout(PROJECT, Branch.DEFAULT);
        ProjectSpace space = new ProjectSpace(PROJECT, checkout.project(), checkout.version());
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        recorder.setAttribute(DOC, "title", title);
        return new ControllerSyncGateway(ada, space).commit(new LogMessage("ada", Instant.now(), "retitle"))
                .newVersion();
    }

    private static void awaitUntil(BooleanSupplier condition, java.util.function.Supplier<String> failure) {
        long deadline = System.currentTimeMillis() + PATIENCE_MILLIS;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError(failure.get());
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while waiting", interrupted);
            }
        }
    }

    /** Every reaction the manager asked for, in order. */
    private static final class RecordingReactions implements AutoUpdateReactions {
        private final List<String> calls = new ArrayList<>();

        synchronized List<String> calls() {
            return List.copyOf(calls);
        }

        @Override
        public synchronized void refreshViews() {
            calls.add("refreshViews");
        }

        @Override
        public synchronized void reloadEditors(String projectId) {
            calls.add("reloadEditors:" + projectId);
        }

        @Override
        public synchronized boolean openMergeWizard(String projectId, SyncGateway sync, ProjectSpace space) {
            calls.add("openMergeWizard:" + projectId);
            return false; // the user dismissed it
        }
    }

    /** Every badge change the manager asked for, in order. */
    private static final class RecordingStatus implements ConflictStatus {
        private final List<String> calls = new ArrayList<>();

        synchronized List<String> calls() {
            return List.copyOf(calls);
        }

        @Override
        public synchronized void markConflicted(String projectId) {
            calls.add("markConflicted:" + projectId);
        }

        @Override
        public synchronized void clearConflicted(String projectId) {
            calls.add("clearConflicted:" + projectId);
        }
    }
}
