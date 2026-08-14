package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.directory.DirectoryFacade;
import com.humanfactor.emf.repository.client.workspace.exchange.WorkspaceExport;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The single façade over the registries, locator, and Core SDK (spec §11). It constructs a
 * {@code SynchronizationController} per project space from its origin {@link ServerInfo} + active
 * {@link UserSession}, routes commit/update/sync through it, and persists the registry on every
 * mutation. P1–P3 are wired; later-phase methods remain stubs.
 */
public final class WorkspaceSdk {

    private final WorkspaceLocator locator;
    private final Workspace workspace;
    private final ConnectionProvider connections;
    private final String clientId;
    private final Clock clock;

    private static final String BRANCH = Branch.DEFAULT;

    private final Map<String, ProjectSpace> openSpaces = new HashMap<>();
    private final Map<String, SynchronizationController> controllers = new HashMap<>();

    public WorkspaceSdk(WorkspaceLocator locator, Workspace workspace, ConnectionProvider connections) {
        this(locator, workspace, connections, "vellum-client", Clock.systemUTC());
    }

    public WorkspaceSdk(WorkspaceLocator locator, Workspace workspace, ConnectionProvider connections,
                        String clientId, Clock clock) {
        this.locator = locator;
        this.workspace = workspace;
        this.connections = connections;
        this.clientId = clientId;
        this.clock = clock;
    }

    /** Locate the workspace at {@code root} with a given connection provider (spec §11). */
    public static WorkspaceSdk open(Path root, ConnectionProvider connections) {
        WorkspaceLocator locator = WorkspaceLocator.atRoot(root);
        return new WorkspaceSdk(locator, locator.locate(), connections);
    }

    /** Locate the workspace at {@code root} with the default HTTPS connection provider (spec §11). */
    public static WorkspaceSdk open(Path root) {
        return open(root, ConnectionProvider.httpDefault());
    }

    // --- servers & sessions ---

    public ServerInfo addServer(String id, String host, int port, Protocol protocol, String repo) {
        ServerInfo server = new ServerInfo(id, host, port, protocol, repo);
        workspace.addServer(server);
        persist();
        return server;
    }

    public UserSession login(String serverId, String username, String password, boolean remember) {
        ServerInfo server = server(serverId);
        RepositoryEndpoint endpoint = server.endpoint();
        if (!(endpoint instanceof RepositoryHttpClient http)) {
            throw new UnsupportedOperationException("login requires an HTTPS server");
        }
        UserSession session = UserSession.login(server, new Credentials(username, password),
                SessionAuthenticator.http(http));
        workspace.addSession(session);
        persist(); // registry stores session metadata only — never the token (spec §13.2)
        return session;
    }

    // --- projects ---

    /** Publish a new project to a server and register it locally (spec §11). */
    public ProjectSpace share(String serverId, String projectId, String localName, Project initial) {
        ServerConnection conn = connect(serverId);
        VersionId root = conn.share(projectId, initial, log("share " + projectId));
        return register(serverId, projectId, localName, initial, root, conn);
    }

    /** Fetch a project's head and register it locally (spec §11). */
    public ProjectSpace checkout(String serverId, String projectId, String localName) {
        ServerConnection conn = connect(serverId);
        CheckoutResult r = conn.checkout(projectId);
        return register(serverId, projectId, localName, r.project(), r.version(), conn);
    }

    public List<ProjectSpaceHandle> list() { return workspace.projectSpaces(); }

    public List<ServerInfo> servers() { return workspace.servers(); }

    /** Materialize a project space (lazily, offline) and wire its controller (spec §11, §5.3). */
    public ProjectSpace use(String localName) {
        ProjectSpace cached = openSpaces.get(localName);
        if (cached != null) return cached;
        ProjectSpaceHandle handle = workspace.handle(localName).orElseThrow(
                () -> new IllegalArgumentException("no project space named " + localName));
        ProjectSpace ps = locator.open(handle);              // base snapshot + replayed pending
        ServerConnection conn = connect(handle.origin().serverId());
        openSpaces.put(localName, ps);
        controllers.put(localName, new SynchronizationController(conn.endpoint(), ps));
        return ps;
    }

    // --- editing & sync ---

    public CommitResult commit(String localName, String message) {
        use(localName);
        CommitResult result = controllers.get(localName).commit(log(message));
        if (result.status() == CommitResult.Status.COMMITTED) advance(localName);
        return result;
    }

    public UpdateResult update(String localName, HeadlessMergePolicy policy) {
        use(localName);
        UpdateResult result = controllers.get(localName).update(policy);
        if (result.status() == UpdateResult.Status.UPDATED || result.status() == UpdateResult.Status.MERGED) {
            advance(localName);
        }
        return result;
    }

    public SyncResult sync(String localName, String message) {
        use(localName);
        SyncResult result = controllers.get(localName).sync(log(message));
        if (result.status() == SyncResult.Status.SYNCED) advance(localName);
        return result;
    }

    /** The unified conflict inbox for a project space against the server head (spec §8.2). */
    public ConflictInbox conflicts(String localName) {
        ProjectSpace ps = use(localName);
        return new ConflictSurface().inbox(ps.project(), ps.pendingOperations(), fetchIncoming(localName, ps));
    }

    /** A speculative merge preview — mutates nothing (spec §8.5). */
    public MergePreview previewUpdate(String localName, HeadlessMergePolicy policy) {
        ProjectSpace ps = use(localName);
        return new ConflictSurface().preview(ps.project(), ps.pendingOperations(), fetchIncoming(localName, ps), policy);
    }

    private List<AbstractOperation> fetchIncoming(String localName, ProjectSpace ps) {
        ProjectSpaceHandle handle = workspace.handle(localName).orElseThrow();
        RepositoryEndpoint endpoint = connect(handle.origin().serverId()).endpoint();
        VersionId head = endpoint.headOf(handle.projectId(), BRANCH);
        if (ps.baseVersion() == null || ps.baseVersion().equals(head)) return List.of();
        return endpoint.getChanges(handle.projectId(), ps.baseVersion(), head);
    }

    // --- internals ---

    private ProjectSpace register(String serverId, String projectId, String localName,
                                  Project base, VersionId version, ServerConnection conn) {
        ServerInfo server = server(serverId);
        Path stateDir = locator.projectDir(projectId);
        ProjectSpace ps = new ProjectSpace(projectId, base, version);
        ProjectSpaceHandle handle = new ProjectSpaceHandle(projectId, localName, server.ref(), version, stateDir);
        locator.checkpoint(handle, ps);   // enable durability (header + pending.log) + state.snap
        workspace.addHandle(handle);
        persist();
        openSpaces.put(localName, ps);
        controllers.put(localName, new SynchronizationController(conn.endpoint(), ps));
        return ps;
    }

    /** After a successful sync: refresh the base snapshot and the handle's base version, then persist. */
    private void advance(String localName) {
        ProjectSpace ps = openSpaces.get(localName);
        ProjectSpaceHandle old = workspace.handle(localName).orElseThrow();
        ProjectSpaceHandle updated = new ProjectSpaceHandle(
                old.projectId(), old.localName(), old.origin(), ps.baseVersion(), old.stateDir());
        workspace.addHandle(updated);
        locator.snapshot(updated, ps);
        persist();
    }

    private ServerConnection connect(String serverId) {
        return connections.connect(server(serverId), activeSession(serverId));
    }

    private ServerInfo server(String serverId) {
        return workspace.servers().stream().filter(s -> s.id().equals(serverId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("no server " + serverId));
    }

    private UserSession activeSession(String serverId) {
        Instant now = clock.instant();
        return workspace.sessions().stream()
                .filter(u -> u.server().serverId().equals(serverId) && u.isActive(now))
                .findFirst().orElse(null);
    }

    private LogMessage log(String message) { return new LogMessage(clientId, clock.instant(), message); }

    private void persist() { locator.persist(workspace); }

    // --- not yet implemented (later phases) ---

    /** Releases open project spaces (their durable pending-log handles); the registry is persisted on every mutation. */
    public void close() {
        openSpaces.values().forEach(ProjectSpace::close);
        openSpaces.clear();
    }
    public void removeServer(String id) { throw new UnsupportedOperationException("stub: removeServer — spec §13.8"); }
    public void logout(String serverId) { throw new UnsupportedOperationException("stub: logout — spec §13.8"); }
    public void forget(String localName, boolean purge) { throw new UnsupportedOperationException("stub: forget — spec §11"); }
    public ApiChangeRecorder edit(String localName) { throw new UnsupportedOperationException("stub: edit — spec §7.3"); }
    public MergeResult resolve(String localName, HeadlessMergePolicy policy) { throw new UnsupportedOperationException("stub: resolve — spec §8.6 (resolution is update(localName, policy))"); }
    public DirectoryFacade dir(String localName) { return new DirectoryFacade(use(localName)); }
    public ProjectSpace checkoutVersion(String localName, VersionId version) { throw new UnsupportedOperationException("stub: checkoutVersion — spec §8.1"); }
    public WorkspaceExport export(Path target) {
        WorkspaceExport export = new com.humanfactor.emf.repository.client.workspace.exchange.WorkspaceExporter().export(workspace);
        try {
            java.nio.file.Files.write(target, new com.humanfactor.emf.repository.client.workspace.exchange.BundleCodec().encode(export));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException("cannot write export bundle", e);
        }
        return export;
    }
    public static WorkspaceSdk importBundle(Path bundle, Path into, byte[] expectedDigest) { throw new UnsupportedOperationException("stub: importBundle — spec §9.6"); }
}
