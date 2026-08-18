package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * The client-side capability to reach one server (spec §4.3): the {@link RepositoryEndpoint} the
 * {@code SynchronizationController} drives for sync, plus the checkout/share operations that live
 * outside that interface. The HTTP binding is a factory here (the JSON transport client is server-free); the
 * in-process binding onto a concrete {@code RepositoryService} lives in {@code cli.InProcessServerConnection}
 * so this client SDK type never imports {@code server} (ADR 0001).
 */
public interface ServerConnection {

    /** The sync endpoint (commit/update/sync) driven by the SynchronizationController. */
    RepositoryEndpoint endpoint();

    /** Fetch a project's head into a local base state (spec §7). */
    CheckoutResult checkout(String projectId);

    /**
     * Fetch a specific historical version into a local base state (spec §8.1). Optional: a binding that
     * cannot address versions directly throws {@link UnsupportedOperationException}. The HTTP and in-process
     * bindings both support it.
     */
    default CheckoutResult checkoutVersion(String projectId, VersionId version) {
        throw new UnsupportedOperationException("checkoutVersion is not supported by this connection");
    }

    /** Publish a new project, returning its root version (spec §6.1). */
    VersionId share(String projectId, Project initial, LogMessage log);

    /** Binding over a session-carrying {@link RepositoryHttpClient} (spec §13.6). */
    static ServerConnection http(RepositoryHttpClient client) {
        return new ServerConnection() {
            @Override public RepositoryEndpoint endpoint() { return client; }
            @Override public CheckoutResult checkout(String projectId) { return client.checkout(projectId, Branch.DEFAULT); }
            @Override public CheckoutResult checkoutVersion(String projectId, VersionId version) { return client.checkoutVersion(projectId, version); }
            @Override public VersionId share(String projectId, Project initial, LogMessage log) {
                return client.share(projectId, initial, log);
            }
        };
    }
}
