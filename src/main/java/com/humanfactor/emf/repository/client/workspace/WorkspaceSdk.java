package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.directory.DirectoryFacade;
import com.humanfactor.emf.repository.client.workspace.exchange.WorkspaceExport;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.version.VersionId;
import java.nio.file.Path;
import java.util.List;

/**
 * The single façade over the registries, locator, and Core SDK (spec §11).
 * Every mutating call leaves the managed store durable before returning.
 */
public final class WorkspaceSdk {

    private final Workspace workspace;
    private final WorkspaceLocator locator;

    public WorkspaceSdk(Workspace workspace, WorkspaceLocator locator) {
        this.workspace = workspace; this.locator = locator;
    }

    /** Locate + recover the workspace at {@code root} (default ~/.vellum) (spec §11). */
    public static WorkspaceSdk open(Path root) {
        throw new UnsupportedOperationException("stub: WorkspaceSdk.open — spec §11");
    }
    public void close() { throw new UnsupportedOperationException("stub: WorkspaceSdk.close — spec §11"); }

    // --- servers & sessions ---
    public ServerInfo addServer(String id, String host, int port, Protocol protocol, String repo) {
        throw new UnsupportedOperationException("stub: WorkspaceSdk.addServer — spec §11");
    }
    public void removeServer(String id) { throw new UnsupportedOperationException("stub: WorkspaceSdk.removeServer — spec §13.8"); }
    public UserSession login(String serverId, String username, String password, boolean remember) {
        throw new UnsupportedOperationException("stub: WorkspaceSdk.login — spec §13.4");
    }
    public void logout(String serverId) { throw new UnsupportedOperationException("stub: WorkspaceSdk.logout — spec §13.8"); }

    // --- projects ---
    public ProjectSpace share(String serverId, String localName, Object fromProject) {
        throw new UnsupportedOperationException("stub: WorkspaceSdk.share — spec §11");
    }
    public ProjectSpace checkout(String serverId, String projectId, String localName) {
        throw new UnsupportedOperationException("stub: WorkspaceSdk.checkout — spec §11");
    }
    public List<ProjectSpaceHandle> list() { throw new UnsupportedOperationException("stub: WorkspaceSdk.list — spec §11"); }
    public ProjectSpace use(String localName) { throw new UnsupportedOperationException("stub: WorkspaceSdk.use — spec §11"); }
    public void forget(String localName, boolean purge) { throw new UnsupportedOperationException("stub: WorkspaceSdk.forget — spec §11"); }

    // --- editing & sync ---
    public ApiChangeRecorder edit(String localName) { throw new UnsupportedOperationException("stub: WorkspaceSdk.edit — spec §7.3"); }
    public CommitResult commit(String localName, String message) { throw new UnsupportedOperationException("stub: WorkspaceSdk.commit — spec §7"); }
    public UpdateResult update(String localName, HeadlessMergePolicy policy, boolean preview) {
        throw new UnsupportedOperationException("stub: WorkspaceSdk.update — spec §8.5");
    }
    public ConflictInbox conflicts(String localName) { throw new UnsupportedOperationException("stub: WorkspaceSdk.conflicts — spec §8.2"); }
    public MergeResult resolve(String localName, HeadlessMergePolicy policy) { throw new UnsupportedOperationException("stub: WorkspaceSdk.resolve — spec §8.6"); }
    public SyncResult sync(String localName, String message) { throw new UnsupportedOperationException("stub: WorkspaceSdk.sync — spec §7"); }

    // --- directory ---
    public DirectoryFacade dir(String localName) { throw new UnsupportedOperationException("stub: WorkspaceSdk.dir — spec §6"); }

    // --- history ---
    public ProjectSpace checkoutVersion(String localName, VersionId version) {
        throw new UnsupportedOperationException("stub: WorkspaceSdk.checkoutVersion — spec §8.1");
    }

    // --- portability ---
    public WorkspaceExport export(Path target) { throw new UnsupportedOperationException("stub: WorkspaceSdk.export — spec §9"); }
    public static WorkspaceSdk importBundle(Path bundle, Path into, byte[] expectedDigest) {
        throw new UnsupportedOperationException("stub: WorkspaceSdk.importBundle — spec §9.6");
    }
}
