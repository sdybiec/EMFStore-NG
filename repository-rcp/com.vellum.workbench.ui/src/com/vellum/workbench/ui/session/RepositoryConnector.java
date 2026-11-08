package com.vellum.workbench.ui.session;

import com.humanfactor.emf.repository.client.workspace.Protocol;
import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.client.workspace.SessionAuthenticator;
import com.humanfactor.emf.repository.clientkit.history.HttpHistoryGateway;
import com.humanfactor.emf.repository.client.health.ClientHealth;
import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor;
import com.humanfactor.emf.repository.clientkit.repo.HttpRepositoryGateway;
import com.humanfactor.emf.repository.clientkit.repo.ServerSession;
import com.humanfactor.emf.repository.clientkit.session.ClientSession;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.vellum.rcp.platform.VellumTrustStore;
import com.vellum.workbench.ui.preferences.VellumPreferences;
import java.net.URI;
import java.net.http.HttpClient;

/**
 * Builds a connected {@link RepositorySession} from server coordinates and credentials (M4; drill-down
 * {@code vellum-rcp-share-checkout.md} §7): logs a {@link RepositoryHttpClient} in over HTTP(S), wraps the resulting
 * session token in the kit's {@link ServerSession} through the {@link SessionAuthenticator} seam, and constructs
 * the M4/M7 gateways over that same client. Pure kit/transport wiring — no SWT — so the UI's Connect handler stays a
 * thin shell over it. Throws whatever the transport raises on a bad host or bad credentials; the caller reports it.
 *
 * <p>It also stands up the offline-first runtime for the connection (ADR&nbsp;0006, Phase&nbsp;1): a
 * {@link ClientSession} state machine driven by the login and by the transport's transparent re-authentication (so
 * an expiry shows as a "reconnecting" blip, not a failure), and a {@link ConnectivityMonitor} that a
 * {@code GET /readyz} probe confirms and that {@link WorkbenchSession#traced} feeds from the outcome of every server
 * call.
 */
public final class RepositoryConnector {

    private RepositoryConnector() {
    }

    public static RepositorySession connect(String host, int port, boolean tls, String user, String password) {
        URI baseUri = URI.create((tls ? "https" : "http") + "://" + host + ":" + port);
        java.time.Duration connectTimeout = java.time.Duration.ofMillis(VellumPreferences.getConnectTimeoutMs());
        // Over TLS, trust the user's managed truststore (P6) in addition to the public CAs — so a self-hosted or
        // self-signed server whose certificate the user has imported (Certificates preferences) is trusted, while an
        // empty truststore leaves ordinary public-CA validation unchanged.
        RepositoryHttpClient client;
        if (tls) {
            client = RepositoryHttpClient.https(baseUri, VellumTrustStore.get().sslContext(), connectTimeout, null);
        } else {
            HttpClient http = HttpClient.newBuilder().connectTimeout(connectTimeout).build();
            client = new RepositoryHttpClient(baseUri, http);
        }

        ClientSession clientSession = new ClientSession(host);
        clientSession.authenticating();
        String sessionId;
        try {
            sessionId = client.login(user, password); // throws on bad credentials / unreachable host
        } catch (RuntimeException loginFailed) {
            clientSession.authenticationFailed();
            throw loginFailed;
        }
        clientSession.authenticated(user);

        // Keep the workbench usable across idle periods: the server session expires after inactivity, so a Commit
        // long after a Share would otherwise fail with "no such session". Re-login + retry once, transparently — and
        // let the ClientSession reflect that recovery so the UI shows "reconnecting" rather than an error.
        client.withAutoReauthentication(user, password)
                .withReauthenticationListener(new RepositoryHttpClient.ReauthenticationListener() {
                    @Override
                    public void onReauthenticating() {
                        clientSession.reauthenticating();
                    }

                    @Override
                    public void onReauthenticated(boolean succeeded) {
                        if (succeeded) {
                            clientSession.reauthenticated();
                        } else {
                            clientSession.reauthenticationFailed();
                        }
                    }
                });

        // Passive-first reachability: WorkbenchSession.traced reports each server call's outcome to this monitor; a
        // GET /readyz probe (checkNow) actively confirms recovery when a Reconnect is requested. Starts ONLINE.
        ConnectivityMonitor connectivity = ConnectivityMonitor.overReadyz(baseUri);

        // The transport's own counters and state, and the monitor following them. Before this, the workbench
        // caught an exception around every call and handed it to the monitor to classify -- while the transport
        // underneath had already decided the same thing structurally. One fact, read twice, in two modules.
        //
        // `traced` still reports outcomes too, for any path that does not go through this client. Both report the
        // same truth and the monitor only transitions on a change, so the overlap is idempotent rather than a
        // second opinion -- and what has actually gone is the second COPY OF THE RULE, not the second reporter.
        ClientHealth health = new ClientHealth();
        client.withHealth(health);
        connectivity.follow(health);

        ServerSession connection = new ServerSession(new ServerInfo(host, host, port, Protocol.HTTPS, null));
        SessionAuthenticator authenticator = credentials -> new SessionId(sessionId);
        connection.login(new Credentials(user, password), authenticator);

        return new RepositorySession(connection, client, new HttpRepositoryGateway(client),
                new HttpHistoryGateway(client), clientSession, connectivity, health);
    }
}
