package com.humanfactor.emf.repository.transport.hessian.client;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.MetamodelEndpoint;
import com.humanfactor.emf.repository.api.ProjectManagementEndpoint;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.transport.hessian.HessianDomainSerializerFactory;
import com.humanfactor.emf.repository.transport.hessian.HessianPaths;
import com.humanfactor.emf.repository.transport.TransportHeaders;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import com.caucho.hessian.io.SerializerFactory;
import javax.net.ssl.SSLContext;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.Map;

/**
 * A Vellum client over the Hessian port: every surface that port serves, behind one connection, one TLS
 * configuration and one session.
 *
 * <p>The port serves four routes because an RPC skeleton dispatches exactly one interface per mount, and that is
 * an implementation constraint clients should not have to carry. Assembling them by hand means four objects,
 * four session bindings and four chances to authenticate three of them — so this holds them together:
 * {@link #useSession} once, and {@link #sync()}, {@link #projects()}, {@link #metamodels()} and
 * {@link #checkout} all speak as that caller.
 *
 * <pre>{@code
 * VellumHessianClient vellum = new VellumHessianClient(URI.create("https://vellum.internal:8090"), tls)
 *         .useSession(jsonClient.login("alice", "…"));   // the session the JSON port minted
 *
 * vellum.projects().share("lib", seed, log, null, null);
 * CheckoutResult baseline = vellum.checkout("lib", Branch.DEFAULT);
 * vellum.sync().commit("lib", Branch.DEFAULT, baseline.version(), changes, log, null);
 * }</pre>
 *
 * <p>What is <em>not</em> here is as deliberate as what is. {@code login} stays on the JSON port: it is the one
 * call that must work without a session, so it carries the throttle, the lockout and the password-hashing cost,
 * none of which this binding implements — a second unthrottled way to guess passwords is not a feature. Blobs
 * and history import/export are bulk byte transfer and belong on a streaming route, not in an RPC return value.
 * Version events and presence cannot be RPC at all: they push.
 */
public final class VellumHessianClient {

    private final URI base;
    private final JavaNetHessianConnectionFactory connections;
    private final SnapshotStreamClient snapshots;
    private final RepositoryEndpoint sync;
    private final ProjectManagementEndpoint projects;
    private final MetamodelEndpoint metamodels;

    /** Connects over plaintext — a loopback or behind-a-proxy deployment. */
    public VellumHessianClient(URI base) {
        this(base, HttpClient.newHttpClient());
    }

    /** Connects over TLS, trusting whatever {@code tls} trusts — typically the port's internal-CA certificate. */
    public VellumHessianClient(URI base, SSLContext tls) {
        this(base, HttpClient.newBuilder().sslContext(tls).build());
    }

    /** Connects over a caller-supplied client, so RPC and the streams share its TLS, timeouts and HTTP/2. */
    public VellumHessianClient(URI base, HttpClient http) {
        this.base = base;
        this.connections = new JavaNetHessianConnectionFactory(http);
        SerializerFactory serializers = HessianDomainSerializerFactory.serializerFactory();
        // A HessianRpcClient rather than the bare proxy: SynchronizationController commits through the
        // token-carrying default, which a dynamic proxy would dispatch remotely to a method the skeleton does
        // not serve. See the note on that class.
        this.sync = new HessianRpcClient(base.resolve(HessianPaths.RPC_PATH), serializers, connections);
        this.projects = HessianProxies.create(
                ProjectManagementEndpoint.class, base.resolve(HessianPaths.RPC_PROJECTS_PATH),
                serializers, connections);
        this.metamodels = HessianProxies.create(
                MetamodelEndpoint.class, base.resolve(HessianPaths.RPC_METAMODELS_PATH), serializers, connections);
        this.snapshots = new SnapshotStreamClient(base.resolve(HessianPaths.CHECKOUT_PATH), http);
    }

    /**
     * Presents {@code sessionId} — from the JSON port's {@code login} — on every route; null clears it. The port
     * is guarded, so without this every call is refused with {@code AuthenticationException}.
     */
    public VellumHessianClient useSession(String sessionId) {
        // One connection factory backs all three proxies, so this reaches them together. The stream client keeps
        // its own header because it does not go through Hessian's connection abstraction at all.
        connections.headers(sessionId == null ? Map.of() : Map.of(TransportHeaders.SESSION, sessionId));
        snapshots.useSession(sessionId);
        return this;
    }

    /** The base URI the routes hang off. */
    public URI base() {
        return base;
    }

    /** Commit, head, changes and the {@code sync} lock — what a {@code SynchronizationController} drives. */
    public RepositoryEndpoint sync() {
        return sync;
    }

    /** Share, branches, tags, history, merge commits and grants. */
    public ProjectManagementEndpoint projects() {
        return projects;
    }

    /** Project metamodels and the node's metamodel catalog. */
    public MetamodelEndpoint metamodels() {
        return metamodels;
    }

    /** Streams a fresh workspace's baseline at the head of {@code branch}. */
    public CheckoutResult checkout(String projectId, String branch) {
        return snapshots.checkout(projectId, branch);
    }

    /** Streams the full snapshot at a specific version. */
    public CheckoutResult checkoutVersion(String projectId, VersionId version) {
        return snapshots.checkoutVersion(projectId, version);
    }

    /** The default branch's baseline. */
    public CheckoutResult checkout(String projectId) {
        return checkout(projectId, Branch.DEFAULT);
    }
}
