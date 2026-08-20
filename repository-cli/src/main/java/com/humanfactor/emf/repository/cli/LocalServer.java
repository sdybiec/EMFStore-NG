package com.humanfactor.emf.repository.cli;

import com.humanfactor.emf.repository.blob.InMemoryBlobStore;
import com.humanfactor.emf.repository.client.workspace.ConnectionProvider;
import com.humanfactor.emf.repository.client.workspace.Protocol;
import com.humanfactor.emf.repository.client.workspace.WorkspaceSdk;
import com.humanfactor.emf.repository.event.InMemoryNotificationTransport;
import com.humanfactor.emf.repository.event.NotificationTransport;
import com.humanfactor.emf.repository.presence.PresenceHub;
import com.humanfactor.emf.repository.presence.RepositoryPresenceAuthorizer;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.transport.jetty.JettyHttpServer;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A batteries-included, self-contained loopback server for trying Vellum and writing tests — the golden-paths
 * design note's Option&nbsp;3, promoting the sample's hand-rolled {@code EmbeddedServer} helper into the SDK.
 *
 * <p>Standing up anything past the bare in-process {@link RepositoryService} otherwise means composing
 * {@link SecuredRepositoryService} + {@link SessionManager} + {@link InMemoryAuthenticationStrategy} +
 * {@link AclAuthorizationStrategy} + {@link RepositoryHttpServer} (+ a blob store + a notification transport) by
 * hand. {@code LocalServer.inMemory()} does that composition with safe defaults so it is one line:
 *
 * <pre>{@code
 * try (LocalServer server = LocalServer.inMemory().withUser("ada", "pw").start()) {
 *     RepositoryHttpClient ada = server.login("ada", "pw");   // authenticated HTTP client, wire path
 *     WorkspaceSdk sdk = server.openWorkspace(root);          // an in-process Workspace SDK against it
 *     ...
 * }
 * }</pre>
 *
 * <p>The server is secured (session auth + ACL authorization), carries an in-memory blob store (so attachments
 * work) and a version-event notification transport (so SSE auto-update works), and binds an ephemeral loopback
 * port by default. It is non-durable — everything lives in memory and is gone on {@link #close()} — which is
 * exactly right for a demo or a test, and deliberately wrong for production, where {@code ServerLauncher} assembles
 * the durable, fleet-capable node from explicit configuration. This lives in {@code cli}, the one module that
 * joins the client SDK to a concrete server (see {@link InProcessServerConnection}); the client SDK itself never
 * depends on the server.
 *
 * <p>The default host is the zero-dependency JDK server (REST + SSE + blobs), so no Jetty is needed. Opt into
 * {@link Builder#withPresence()} to host on embedded Jetty with a WebSocket presence hub — the one capability the JDK
 * host lacks — which then requires the Jetty stack on the runtime classpath.
 */
public final class LocalServer implements AutoCloseable {

    /** The registry id {@link #openWorkspace(Path)} registers this server under. */
    public static final String SERVER_ID = "local";

    /** The default user seeded when the builder is started with none configured. */
    public static final String DEFAULT_USER = "vellum";

    /** The default password for {@link #DEFAULT_USER}. */
    public static final String DEFAULT_PASSWORD = "vellum";

    private final RepositoryService service;
    private final SessionManager sessions;
    private final Map<String, String> users;
    private final URI uri;
    private final int port;
    private final Runnable stop;

    private LocalServer(RepositoryService service, SessionManager sessions, Map<String, String> users,
                        URI uri, int port, Runnable stop) {
        this.service = service;
        this.sessions = sessions;
        this.users = users;
        this.uri = uri;
        this.port = port;
        this.stop = stop;
    }

    /** A builder for an in-memory {@link LocalServer} with batteries-included defaults. */
    public static Builder inMemory() {
        return new Builder();
    }

    /**
     * Fluent builder. Every knob has a safe default: no explicit user seeds {@link #DEFAULT_USER}, the port is
     * ephemeral (0), and the worker pool is small — enough for a demo or a test, tunable for more.
     */
    public static final class Builder {
        private final Map<String, String> users = new LinkedHashMap<>();
        private int port = 0;
        private int workerThreads = 6;
        private boolean presence;

        /** Seed a login. Calling this more than once adds more users; the first added is {@link #login()}'s default. */
        public Builder withUser(String username, String password) {
            users.put(username, password);
            return this;
        }

        /** Bind a fixed port instead of an ephemeral one (0, the default). */
        public Builder withPort(int port) {
            this.port = port;
            return this;
        }

        /** Size the request worker pool (default 6). */
        public Builder withWorkerThreads(int workerThreads) {
            this.workerThreads = workerThreads;
            return this;
        }

        /**
         * Host the node on embedded Jetty with a WebSocket {@code PresenceHub} — the "also here" co-editing signal —
         * READ-gated by the same sessions/ACL the REST port enforces. The one capability the default JDK host lacks
         * (it has no WebSocket). <b>Requires the embedded Jetty stack on the runtime classpath</b> (it is
         * {@code provided} scope on {@code repository-server}); a caller that opts in supplies the Jetty jars, else
         * {@link #start()} fails with a {@link NoClassDefFoundError} naming them.
         */
        public Builder withPresence() {
            this.presence = true;
            return this;
        }

        /** Compose and start the node, returning the live {@link LocalServer} bound to its real port. */
        public LocalServer start() {
            if (users.isEmpty()) {
                users.put(DEFAULT_USER, DEFAULT_PASSWORD);
            }
            InMemoryAuthenticationStrategy auth = new InMemoryAuthenticationStrategy();
            users.forEach(auth::addUser);
            SessionManager sessions = new SessionManager(auth);
            NotificationTransport bus = new InMemoryNotificationTransport();
            RepositoryService service =
                    new RepositoryService(new InMemoryPersistenceProvider()).withNotifications(bus);
            SecuredRepositoryService secured =
                    new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy());

            int boundPort;
            Runnable stop;
            if (presence) {
                // One Jetty server fronts the JDK request handler (REST + SSE + blobs) AND the WebSocket presence
                // endpoint, READ-gated by the same sessions/ACL; a revoked READ severs the user's sockets.
                RepositoryHttpServer handler = RepositoryHttpServer.handler(secured, sessions)
                        .withNotifications(bus)
                        .withBlobStore(new InMemoryBlobStore());
                PresenceHub hub = new PresenceHub();
                secured.withRevocationListener(hub::disconnect);
                JettyHttpServer jetty = new JettyHttpServer(handler::handle, port)
                        .withPresence(hub, new RepositoryPresenceAuthorizer(secured, sessions))
                        .start();
                boundPort = jetty.port();
                stop = jetty::stop;
            } else {
                RepositoryHttpServer server = new RepositoryHttpServer(secured, sessions, port)
                        .withWorkerThreads(workerThreads)
                        .withNotifications(bus)
                        .withBlobStore(new InMemoryBlobStore())
                        .start();
                boundPort = server.port();
                stop = server::stop;
            }
            URI uri = URI.create("http://localhost:" + boundPort);
            return new LocalServer(service, sessions, Map.copyOf(users), uri, boundPort, stop);
        }
    }

    /** The bound loopback port (the real port even when an ephemeral 0 was requested). */
    public int port() {
        return port;
    }

    /** The base URI clients connect to ({@code http://localhost:<port>}). */
    public URI uri() {
        return uri;
    }

    /**
     * The in-JVM {@link RepositoryService} this node fronts — the <em>unsecured</em> service, for wiring a client
     * straight to it in-process (see {@link #openWorkspace(Path)} and {@link InProcessServerConnection}). The HTTP
     * port in front of it is secured; this accessor is the direct, no-auth seam for tests and embedding.
     */
    public RepositoryService service() {
        return service;
    }

    /** The session manager behind the secured HTTP port. */
    public SessionManager sessions() {
        return sessions;
    }

    /** A fresh {@link RepositoryHttpClient} logged in as {@code username} over the secured HTTP port. */
    public RepositoryHttpClient login(String username, String password) {
        RepositoryHttpClient client = new RepositoryHttpClient(uri, HttpClient.newHttpClient());
        client.login(username, password);
        return client;
    }

    /** A fresh {@link RepositoryHttpClient} logged in as the first configured user. */
    public RepositoryHttpClient login() {
        Map.Entry<String, String> first = users.entrySet().iterator().next();
        return login(first.getKey(), first.getValue());
    }

    /**
     * Open a {@link WorkspaceSdk} at {@code root} wired <em>in-process</em> to this server's {@link #service()} and
     * pre-registered under {@link #SERVER_ID} — the shortest path to the offline collaboration loop (share /
     * checkout / commit / update). The caller shares or checks out by project id from there. This binds through
     * {@link InProcessServerConnection}, so it drives the same in-JVM service the HTTP port fronts without a network
     * round-trip or a login; use {@link #login()} for the authenticated wire path.
     */
    public WorkspaceSdk openWorkspace(Path root) {
        ConnectionProvider provider = (server, session) -> InProcessServerConnection.of(service);
        WorkspaceSdk sdk = WorkspaceSdk.open(root, provider);
        sdk.addServer(SERVER_ID, "localhost", port, Protocol.IN_PROCESS, "");
        return sdk;
    }

    /** Stops the HTTP port and releases the node. Idempotent via the server's own stop. */
    @Override
    public void close() {
        stop.run();
    }
}
