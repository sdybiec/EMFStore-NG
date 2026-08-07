package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.server.RepositoryEndpoint;

/**
 * Immutable connection descriptor for a remote Vellum server (spec §4.3).
 * Carries no secret — credentials live in the CredentialStore (spec §13).
 */
public record ServerInfo(String id, String host, int port, Protocol protocol, String repository) {

    public ServerRef ref() { return new ServerRef(id); }

    /** Build the transport client for this server (spec §4.3). */
    public RepositoryEndpoint endpoint() {
        throw new UnsupportedOperationException("stub: ServerInfo.endpoint — spec §4.3");
    }
}
