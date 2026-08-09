package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;

/**
 * Seam that yields a {@link ServerConnection} for a server + session (spec §4.3, §13.4).
 * The default binding builds an authenticated HTTPS connection from the {@link ServerInfo};
 * tests inject an in-process provider.
 */
@FunctionalInterface
public interface ConnectionProvider {

    ServerConnection connect(ServerInfo server, UserSession session);

    /** Production default: build a session-carrying HTTPS connection (spec §13.6). */
    static ConnectionProvider httpDefault() {
        return (server, session) -> {
            RepositoryEndpoint endpoint = server.endpoint();
            if (endpoint instanceof RepositoryHttpClient http) {
                if (session != null && session.session() != null) {
                    http.useSession(session.session().value());
                }
                return ServerConnection.http(http);
            }
            throw new UnsupportedOperationException(
                "the default provider builds HTTPS connections only; supply a ConnectionProvider for "
                    + server.protocol());
        };
    }
}
