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

import com.humanfactor.emf.repository.security.AuthenticationException;

import com.caucho.hessian.io.SerializerFactory;
import javax.net.ssl.SSLContext;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.Map;
import java.util.function.Supplier;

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
    private final HybridRepositoryClient hybrid;
    private final RepositoryEndpoint sync;
    private final ProjectManagementEndpoint projects;
    private final MetamodelEndpoint metamodels;
    private volatile String session;
    private volatile Supplier<String> refresh; // null ⇒ an expired session simply surfaces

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
        // A HessianRpcClient rather than the bare proxy: it is the only implementation of this interface that
        // overrides every one of its default methods, which is what keeps the token-carrying commit on the wire.
        // See the note on that class.
        //
        // Wrapped in a HybridRepositoryClient, which is what gives this port a streamed commit and a streamed
        // getChanges rather than one buffered object graph per call. The RPC half is handed in rather than built
        // inside, so all four routes still share one connection factory and one session binding.
        HessianRpcClient rpc = new HessianRpcClient(base.resolve(HessianPaths.RPC_PATH), serializers, connections);
        this.hybrid = new HybridRepositoryClient(base, http, rpc);
        this.sync = retrying(RepositoryEndpoint.class, hybrid);
        this.projects = retrying(ProjectManagementEndpoint.class, HessianProxies.create(
                ProjectManagementEndpoint.class, base.resolve(HessianPaths.RPC_PROJECTS_PATH),
                serializers, connections));
        this.metamodels = retrying(MetamodelEndpoint.class, HessianProxies.create(
                MetamodelEndpoint.class, base.resolve(HessianPaths.RPC_METAMODELS_PATH), serializers, connections));
        this.snapshots = new SnapshotStreamClient(base.resolve(HessianPaths.CHECKOUT_PATH), http);
    }

    /**
     * Presents {@code sessionId} — from the JSON port's {@code login} — on every route; null clears it. The port
     * is guarded, so without this every call is refused with {@code AuthenticationException}.
     */
    public VellumHessianClient useSession(String sessionId) {
        // One connection factory backs all three proxies, so this reaches them together. The stream client keeps
        // its own header because it does not go through Hessian's connection abstraction at all.
        this.session = sessionId;
        connections.headers(sessionId == null ? Map.of() : Map.of(TransportHeaders.SESSION, sessionId));
        snapshots.useSession(sessionId);
        // The streaming commit and change routes do not go through Hessian's connection abstraction either, so
        // they need the credential set on them directly — the omission that made this transport undeployable.
        hybrid.useSession(sessionId);
        return this;
    }

    /**
     * Recovers transparently from an expired session: on an {@link AuthenticationException} any route raises,
     * {@code sessions} is asked for a fresh session id, and the call is retried <b>once</b>.
     *
     * <p>Sessions expire — thirty minutes by default — so without this a long-lived Hessian client works until
     * the TTL and then fails every call forever, while a JSON client on the same node recovers by itself
     * ({@code RepositoryHttpClient.withAutoReauthentication}). That asymmetry is not a design choice anyone
     * made; it is the JSON client having grown the feature and this one not existing yet.
     *
     * <p>The supplier rather than a username and password, because this binding deliberately cannot log in:
     * {@code login} is the one call that must work without a session, so it carries the throttle, the lockout
     * and the password-hashing cost, and it lives on the JSON port. So the caller supplies the credential
     * source it already has — typically {@code () -> jsonClient.login(user, password)} — and the retry is this
     * client's business while authentication stays where it is guarded. It doubles as the observation point the
     * JSON client needs a separate listener for: the supplier is called exactly when a re-auth is attempted.
     *
     * <p>Returning {@code null} (or throwing) means "no fresh session", and the caller's original
     * {@code AuthenticationException} is what surfaces — a re-login failure must not be reported as though it
     * were the problem the caller hit.
     */
    public VellumHessianClient withSessionRefresh(Supplier<String> sessions) {
        this.refresh = sessions;
        return this;
    }

    /**
     * Wraps {@code target} so an {@link AuthenticationException} triggers one refresh-and-retry.
     *
     * <p>Applied to every RPC surface rather than to the sync one alone: a session expires for the whole client
     * at once, so a recovery that covered only the route the caller happened to use first would leave the others
     * failing for a reason that had already been fixed.
     */
    @SuppressWarnings("unchecked")
    private <T> T retrying(Class<T> api, T target) {
        return (T) Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[] {api}, (proxy, method, args) -> {
            try {
                return invoke(method, target, args);
            } catch (AuthenticationException expired) {
                if (!refreshSession()) {
                    throw expired; // no refresher, or it could not produce one — the caller's error stands
                }
                return invoke(method, target, args);
            }
        });
    }

    private static Object invoke(java.lang.reflect.Method method, Object target, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause(); // the endpoint's own exception, not the reflection wrapper
        }
    }

    /**
     * Asks for a fresh session and rebinds it; false when there is nothing to ask or it declined.
     *
     * <p>Synchronized, and it re-reads the session first: several routes can fail together on the same expiry,
     * and without the check each would run its own re-login and the last would win. One refresh serves them all,
     * which is also what keeps a failing supplier from being called once per concurrent call.
     */
    private synchronized boolean refreshSession() {
        Supplier<String> sessions = refresh;
        if (sessions == null) {
            return false;
        }
        String stale = session;
        String fresh;
        try {
            fresh = sessions.get();
        } catch (RuntimeException declined) {
            return false; // surface the caller's original AuthenticationException, not the re-login's
        }
        if (fresh == null || fresh.equals(stale)) {
            return false;
        }
        useSession(fresh);
        return true;
    }

    /** The base URI the routes hang off. */
    public URI base() {
        return base;
    }

    /**
     * Commit, head, changes and the {@code sync} lock — what a {@code SynchronizationController} drives.
     *
     * <p>Routed per call rather than all over RPC: {@code headOf} and the two lock calls, and a commit below
     * {@link HybridRepositoryClient#DEFAULT_STREAM_THRESHOLD} operations, go over binary RPC; a larger commit
     * and every {@code getChanges} are streamed a frame at a time. A caller sees one
     * {@link RepositoryEndpoint} and does not choose.
     */
    public RepositoryEndpoint sync() {
        return sync;
    }

    /** The operation count at or above which a commit streams instead of using RPC. */
    public VellumHessianClient withStreamThreshold(int operations) {
        hybrid.withStreamThreshold(operations);
        return this;
    }

    /**
     * Which wire the last {@link #sync()} commit used — {@code "rpc"} or {@code "stream"}; null before the first.
     *
     * <p>Exposed because the routing is otherwise unobservable from outside, and an unobservable choice cannot be
     * tested for: a commit that lands is equally consistent with either wire, so a test asserting only that it
     * landed would pass with the routing removed entirely.
     */
    public String lastCommitTransport() {
        return hybrid.lastCommitTransport();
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
        return recovering(() -> snapshots.checkout(projectId, branch));
    }

    /** Streams the full snapshot at a specific version. */
    public CheckoutResult checkoutVersion(String projectId, VersionId version) {
        return recovering(() -> snapshots.checkoutVersion(projectId, version));
    }

    /** The stream client is a class, not an interface, so it gets the same recovery without a proxy. */
    private CheckoutResult recovering(Supplier<CheckoutResult> call) {
        try {
            return call.get();
        } catch (AuthenticationException expired) {
            if (!refreshSession()) {
                throw expired;
            }
            return call.get();
        }
    }

    /** The default branch's baseline. */
    public CheckoutResult checkout(String projectId) {
        return checkout(projectId, Branch.DEFAULT);
    }
}
