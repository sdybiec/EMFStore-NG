package com.humanfactor.emf.repository.sample.extlibrary;

import com.humanfactor.emf.repository.event.InMemoryNotificationTransport;
import com.humanfactor.emf.repository.event.NotificationTransport;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;

import java.net.URI;
import java.net.http.HttpClient;

/**
 * A real loopback Vellum server for the sample tours — HTTP, sessions, ACLs and the version-event stream, wired the
 * way a deployment wires them. Shared by {@link ReadOnlyFollowerTour} and {@link ProjectionTour} so a tour that
 * demonstrates behaviour against a server is demonstrating it against the <em>same</em> server, not against a
 * second bootstrap that could drift from the first.
 *
 * <p>The store, the {@link SessionManager} and the {@link AclAuthorizationStrategy} are supplied by the caller
 * rather than created here, which is what lets a tour stop the server and start another on the same port against
 * surviving state — a rolling deploy or a crash-and-recover, rather than a database wipe. Hand the second server a
 * fresh ACL strategy instead and the followers come back to a 403: a project's grants live in the authorization
 * store, not in the version log.
 *
 * <p>The notification bus, by contrast, is created here and dies with the server: it is live routing state, and a
 * restarted server rebuilds it as clients re-subscribe.
 */
final class SampleServer implements AutoCloseable {

    private final RepositoryHttpServer server;
    private final URI baseUri;
    private final String user;
    private final String password;

    private SampleServer(RepositoryHttpServer server, URI baseUri, String user, String password) {
        this.server = server;
        this.baseUri = baseUri;
        this.user = user;
        this.password = password;
    }

    /**
     * @param port 0 to take any free port; a previously-returned {@link #port()} to restart on the same one
     */
    static SampleServer start(PersistenceProvider store, SessionManager sessions, AclAuthorizationStrategy acl,
                              int port, String user, String password) {
        NotificationTransport bus = new InMemoryNotificationTransport();
        RepositoryService service = new RepositoryService(store).withNotifications(bus);
        SecuredRepositoryService secured = new SecuredRepositoryService(service, sessions, acl);
        RepositoryHttpServer http = new RepositoryHttpServer(secured, sessions, port)
                .withWorkerThreads(12) // one thread per open SSE stream, plus headroom for request traffic
                .withNotifications(bus)
                .start();
        return new SampleServer(http, URI.create("http://localhost:" + http.port()), user, password);
    }

    int port() {
        return server.port();
    }

    /** A fresh authenticated client. Each caller gets its own, as separate processes would. */
    RepositoryHttpClient login() {
        RepositoryHttpClient client = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        client.login(user, password);
        return client;
    }

    @Override
    public void close() {
        server.stop();
    }
}
