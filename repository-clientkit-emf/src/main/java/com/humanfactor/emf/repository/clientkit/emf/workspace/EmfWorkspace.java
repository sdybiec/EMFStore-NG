package com.humanfactor.emf.repository.clientkit.emf.workspace;

import com.humanfactor.emf.repository.client.workspace.ServerConnection;
import com.humanfactor.emf.repository.model.Project;

import org.eclipse.emf.ecore.EPackage;

import java.time.Clock;

/**
 * The EMF-flavored entry point (golden-paths design note §Option 2): binds one {@link ServerConnection} and hands
 * back EMF-backed {@link EmfWorkspaceProject} handles — the same shape as the neutral façade, one binding down.
 *
 * <pre>{@code
 * // over an authenticated HTTP client:
 * EmfWorkspaceProject p = EmfWorkspace.of(ServerConnection.http(httpClient)).checkout("library", extlibPackage);
 * // or in-process, straight onto a RepositoryService (e.g. a LocalServer):
 * EmfWorkspaceProject p = EmfWorkspace.of(InProcessServerConnection.of(server.service())).checkout("library", pkg);
 * }</pre>
 *
 * <p>A {@link ServerConnection} is deliberately the input rather than the neutral {@code WorkspaceSdk}: the EMF
 * binding builds its own write-through {@code EmfProject}-backed project space (not the SDK's neutral one), so it
 * layers onto the connection seam without reaching into the SDK's registry. Both the HTTP
 * ({@code ServerConnection.http(...)}) and in-process ({@code InProcessServerConnection.of(...)}) bindings work.
 */
public final class EmfWorkspace {

    /** The default client id stamped into commit log messages. */
    public static final String DEFAULT_CLIENT_ID = "vellum-emf";

    private final ServerConnection connection;
    private final String clientId;
    private final Clock clock;

    private EmfWorkspace(ServerConnection connection, String clientId, Clock clock) {
        this.connection = connection;
        this.clientId = clientId;
        this.clock = clock;
    }

    /** Bind a connection with default identity ({@link #DEFAULT_CLIENT_ID}) and the system clock. */
    public static EmfWorkspace of(ServerConnection connection) {
        return new EmfWorkspace(connection, DEFAULT_CLIENT_ID, Clock.systemUTC());
    }

    /** Bind a connection with an explicit client id (stamped into commit log messages) and clock. */
    public static EmfWorkspace of(ServerConnection connection, String clientId, Clock clock) {
        return new EmfWorkspace(connection, clientId, clock);
    }

    /**
     * Check out {@code projectId}'s head as an EMF-backed handle over a live resource named for the project. The
     * {@code metamodel} is the {@link EPackage} the checked-out model conforms to.
     */
    public EmfWorkspaceProject checkout(String projectId, EPackage metamodel) {
        return checkout(projectId, metamodel, projectId + ".xmi");
    }

    /** {@link #checkout(String, EPackage)} with an explicit resource URI name. */
    public EmfWorkspaceProject checkout(String projectId, EPackage metamodel, String resourceName) {
        return EmfWorkspaceProject.checkout(connection, projectId, metamodel, resourceName, clientId, clock);
    }

    /** Publish {@code seed} as a new project and return an EMF-backed handle over it. */
    public EmfWorkspaceProject share(String projectId, Project seed, EPackage metamodel, String message) {
        return share(projectId, seed, metamodel, message, projectId + ".xmi");
    }

    /** {@link #share(String, Project, EPackage, String)} with an explicit resource URI name. */
    public EmfWorkspaceProject share(String projectId, Project seed, EPackage metamodel, String message,
                                     String resourceName) {
        return EmfWorkspaceProject.share(connection, projectId, seed, metamodel, message, resourceName, clientId, clock);
    }
}
