package com.humanfactor.emf.repository.cli;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.workspace.ServerConnection;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.progress.CurrentWork;
import com.humanfactor.emf.repository.progress.WorkCounter;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * The in-process {@link ServerConnection} binding — wires a client-side {@code ServerConnection} straight onto
 * an in-JVM {@link RepositoryService} for tests and the embedded / demo CLI. It lives here, in {@code cli},
 * rather than in the client SDK so {@code client.workspace} never imports {@code server}: this is the one place
 * the client-facing SDK is joined to a concrete server (ADR 0001, extraction #1 — the residual that kept the
 * client depending on the server, relocated out). The HTTP binding stays a factory on {@code ServerConnection}
 * itself, since the JSON transport client is already server-free.
 */
public final class InProcessServerConnection {

    private InProcessServerConnection() {
    }

    /** A {@link ServerConnection} backed directly by an in-JVM {@link RepositoryService}. */
    public static ServerConnection of(RepositoryService service) {
        return new ServerConnection() {
            @Override public RepositoryEndpoint endpoint() {
                return service;
            }

            @Override public CheckoutResult checkout(String projectId) {
                return service.checkout(projectId);
            }

            /**
             * {@inheritDoc}
             *
             * <p>The binding that can report, and the only one: the decode runs on this thread, inside this
             * call, so {@code CurrentWork} carries the counter to {@code BinaryVersionCodec.readProject}
             * without {@code RepositoryService}, {@code VersioningEngine} or the provider interfaces taking a
             * progress argument. The HTTP binding leaves the default in place and reports nothing, which is
             * correct rather than unfinished — see {@code ServerConnection.checkout(String, WorkCounter)}.
             */
            @Override public CheckoutResult checkout(String projectId, WorkCounter counter) {
                try (CurrentWork.Scope scope = CurrentWork.enter(counter)) {
                    return service.checkout(projectId);
                }
            }

            @Override public CheckoutResult checkoutVersion(String projectId, VersionId version) {
                return service.checkoutVersion(projectId, version);
            }

            @Override public VersionId share(String projectId, Project initial, LogMessage log) {
                return service.share(projectId, initial, log).id();
            }
        };
    }
}
