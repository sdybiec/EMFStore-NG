package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;

/**
 * The shell's connection seam for the sync operations behind the Vellum menu (Share / Commit / Update). A demo shell
 * should not embed HTTP or the kit's {@code SyncGateway} wiring directly — it talks to this small facade, so the
 * offline-first design stays honest: with no server the Vellum menu's actions are simply disabled.
 *
 * <p>The default is {@link #OFFLINE}. A real deployment provides an implementation that bridges these three calls to
 * the kit's {@code SyncGateway}/{@code ControllerSyncGateway} (commit/update) and {@code WorkspaceView.share} over a
 * connected HTTP client; {@link InMemoryVellumConnection} is a self-contained, single-process stand-in used by the
 * runnable demo and the test.
 */
public interface VellumConnection {

    boolean isConnected();

    /** Promote a LOCAL project to the server (mint v0). Returns {@code true} on success. */
    boolean share(ProjectSpaceView project);

    /** Push the project's pending edits to the server. */
    CommitOutcome commit(ProjectSpaceView project, String message);

    /** Pull any newer server versions into the project. */
    UpdateOutcome update(ProjectSpaceView project);

    /** The result of a commit: whether it succeeded, how many operations it pushed, and a short human detail. */
    record CommitOutcome(boolean ok, int operations, String detail) { }

    /** The result of an update: whether the project was already current, how many versions applied, and a detail. */
    record UpdateOutcome(boolean upToDate, int applied, String detail) { }

    /** The no-server default: not connected, so every operation is a no-op and the Vellum menu stays disabled. */
    VellumConnection OFFLINE = new VellumConnection() {
        @Override
        public boolean isConnected() {
            return false;
        }

        @Override
        public boolean share(ProjectSpaceView project) {
            return false;
        }

        @Override
        public CommitOutcome commit(ProjectSpaceView project, String message) {
            return new CommitOutcome(false, 0, "offline");
        }

        @Override
        public UpdateOutcome update(ProjectSpaceView project) {
            return new UpdateOutcome(true, 0, "offline");
        }
    };
}
