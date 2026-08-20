package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.client.workspace.ConflictSurface;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.Canonization;
import com.humanfactor.emf.repository.transport.VersionSummary;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.List;
import java.util.Objects;

/**
 * Production {@link SyncGateway} over a {@link ProjectSpace} and a {@link SynchronizationController} (drill-down
 * {@code vellum-rcp-commit-update-dialogs.md} §3, §4). Commit/update run through the controller; the preview uses
 * the controller's {@code previewUpdate()} (the M5 client convenience) and fills the workbench-facing
 * {@link UpdatePreview}'s version count from history topology. Default branch.
 */
public final class ControllerSyncGateway implements SyncGateway {

    private final RepositoryHttpClient client;
    private final ProjectSpace projectSpace;
    private final SynchronizationController controller;
    private final String projectId;

    public ControllerSyncGateway(RepositoryHttpClient client, ProjectSpace projectSpace) {
        this.client = Objects.requireNonNull(client, "client");
        this.projectSpace = Objects.requireNonNull(projectSpace, "projectSpace");
        this.controller = new SynchronizationController(client, projectSpace);
        this.projectId = projectSpace.projectId();
    }

    @Override
    public List<AbstractOperation> pendingCanonized() {
        return Canonization.canonize(projectSpace.pendingOperations());
    }

    @Override
    public NameResolver names() {
        // The base resolver over the local working copy; the view-model overlays its change set's captured elements.
        return NameResolver.forProject(projectSpace.project());
    }

    @Override
    public CommitResult commit(LogMessage log) {
        return controller.commit(log);
    }

    @Override
    public UpdatePreview previewUpdate() {
        com.humanfactor.emf.repository.client.UpdatePreview preview = controller.previewUpdate();
        int versionCount = preview.isUpToDate() ? 0 : countVersionsBetween(preview.base(), preview.head());
        return new UpdatePreview(preview.base(), preview.head(), preview.incoming(), versionCount);
    }

    @Override
    public UpdateResult update() {
        return controller.update();
    }

    @Override
    public SyncResult sync(LogMessage log) {
        return controller.sync(log);
    }

    @Override
    public SyncResult sync(LogMessage log, HeadlessMergePolicy policy) {
        return controller.sync(log, policy);
    }

    @Override
    public ConflictInbox conflicts() {
        // (current project, local pending, incoming span) → the unified inbox — same inputs the SDK uses.
        List<AbstractOperation> incoming = controller.previewUpdate().incoming();
        return new ConflictSurface().inbox(projectSpace.project(), projectSpace.pendingOperations(), incoming);
    }

    @Override
    public UpdateResult resolveWith(InteractiveMergePolicy.MergeChoicePrompt prompt) {
        return controller.update(new InteractiveMergePolicy(prompt));
    }

    /** Versions crossed on the default branch between {@code base} and {@code head} (linear, oldest-first). */
    private int countVersionsBetween(VersionId base, VersionId head) {
        List<VersionSummary> history = client.history(projectId, Branch.DEFAULT);
        int baseIndex = -1;
        int headIndex = -1;
        for (int i = 0; i < history.size(); i++) {
            VersionId id = history.get(i).id();
            if (id.equals(base)) {
                baseIndex = i;
            }
            if (id.equals(head)) {
                headIndex = i;
            }
        }
        return baseIndex >= 0 && headIndex >= 0 ? Math.max(0, headIndex - baseIndex) : 0;
    }
}
