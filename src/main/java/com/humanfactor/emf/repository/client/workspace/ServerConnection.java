package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.RepositoryEndpoint;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.RepositoryService.CheckoutResult;
import com.humanfactor.emf.repository.transport.http.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * The client-side capability to reach one server (spec §4.3): the {@link RepositoryEndpoint} the
 * {@code SynchronizationController} drives for sync, plus the checkout/share operations that live
 * outside that interface. Bindings for in-process and HTTP servers are provided as factories.
 */
public interface ServerConnection {

    /** The sync endpoint (commit/update/sync) driven by the SynchronizationController. */
    RepositoryEndpoint endpoint();

    /** Fetch a project's head into a local base state (spec §7). */
    CheckoutResult checkout(String projectId);

    /** Publish a new project, returning its root version (spec §6.1). */
    VersionId share(String projectId, Project initial, LogMessage log);

    /** Binding over an in-process {@link RepositoryService} — tests and embedded use. */
    static ServerConnection inProcess(RepositoryService service) {
        return new ServerConnection() {
            @Override public RepositoryEndpoint endpoint() { return service; }
            @Override public CheckoutResult checkout(String projectId) { return service.checkout(projectId); }
            @Override public VersionId share(String projectId, Project initial, LogMessage log) {
                return service.share(projectId, initial, log).id();
            }
        };
    }

    /** Binding over a session-carrying {@link RepositoryHttpClient} (spec §13.6). */
    static ServerConnection http(RepositoryHttpClient client) {
        return new ServerConnection() {
            @Override public RepositoryEndpoint endpoint() { return client; }
            @Override public CheckoutResult checkout(String projectId) { return client.checkout(projectId, Branch.DEFAULT); }
            @Override public VersionId share(String projectId, Project initial, LogMessage log) {
                return client.share(projectId, initial, log);
            }
        };
    }
}
