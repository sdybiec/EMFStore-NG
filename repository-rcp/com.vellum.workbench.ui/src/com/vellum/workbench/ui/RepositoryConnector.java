package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.client.workspace.Protocol;
import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.client.workspace.SessionAuthenticator;
import com.humanfactor.emf.repository.clientkit.history.HttpHistoryGateway;
import com.humanfactor.emf.repository.clientkit.repo.HttpRepositoryGateway;
import com.humanfactor.emf.repository.clientkit.repo.ServerConnection;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import java.net.URI;
import java.net.http.HttpClient;

/**
 * Builds a connected {@link RepositorySession} from server coordinates and credentials (M4; drill-down
 * {@code vellum-rcp-share-checkout.md} §7): logs a {@link RepositoryHttpClient} in over HTTP(S), wraps the resulting
 * session token in the kit's {@link ServerConnection} through the {@link SessionAuthenticator} seam, and constructs
 * the M4/M7 gateways over that same client. Pure kit/transport wiring — no SWT — so the UI's Connect handler stays a
 * thin shell over it. Throws whatever the transport raises on a bad host or bad credentials; the caller reports it.
 */
public final class RepositoryConnector {

    private RepositoryConnector() {
    }

    public static RepositorySession connect(String host, int port, boolean tls, String user, String password) {
        URI baseUri = URI.create((tls ? "https" : "http") + "://" + host + ":" + port);
        RepositoryHttpClient client = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        String sessionId = client.login(user, password); // throws on bad credentials / unreachable host
        // Keep the workbench usable across idle periods: the server session expires after inactivity, so a Commit
        // long after a Share would otherwise fail with "no such session". Re-login + retry once, transparently.
        client.withAutoReauthentication(user, password);

        ServerConnection connection = new ServerConnection(new ServerInfo(host, host, port, Protocol.HTTPS, null));
        SessionAuthenticator authenticator = credentials -> new SessionId(sessionId);
        connection.login(new Credentials(user, password), authenticator);

        return new RepositorySession(
                connection, client, new HttpRepositoryGateway(client), new HttpHistoryGateway(client));
    }
}
