package com.humanfactor.emf.repository.transport.hessian.client;

import com.humanfactor.emf.repository.transport.TransportException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.transport.hessian.HessianDomainSerializerFactory;

import com.caucho.hessian.client.HessianProxyFactory;
import com.caucho.hessian.io.SerializerFactory;
import java.net.MalformedURLException;
import java.net.URI;
import com.humanfactor.emf.repository.transport.TransportHeaders;
import java.net.http.HttpClient;
import java.util.List;
import java.util.Map;

/**
 * The prototype <em>RPC</em> Hessian client stub (spec §3.2) — the interface-proxy alternative to the
 * neutral-map {@link RemoteRepositoryService}. There is almost no client code: a
 * {@link HessianProxyFactory} produces a dynamic proxy that already implements
 * {@link RepositoryEndpoint} and turns each method call into a Hessian request over HTTP, and this
 * class simply delegates to it (so a {@code SynchronizationController} drives it exactly as any other
 * {@code RepositoryEndpoint}). Domain objects travel raw, marshaled by
 * {@link HessianDomainSerializerFactory}; server exceptions re-throw through the proxy as Hessian
 * faults; every reply is decoded under the type-allowlist guard.
 *
 * <p>Note {@code HessianProxyFactory} uses its own {@code URLConnection}-based HTTP stack (not
 * {@code java.net.http}); {@code setConnectTimeout}/{@code setReadTimeout} configure it.
 */
public final class HessianRpcClient implements RepositoryEndpoint {

    private final RepositoryEndpoint proxy;
    private final JavaNetHessianConnectionFactory connections;

    public HessianRpcClient(URI base) {
        this(base, HessianDomainSerializerFactory.serializerFactory(), HttpClient.newHttpClient());
    }

    public HessianRpcClient(URI base, SerializerFactory serializers) {
        this(base, serializers, HttpClient.newHttpClient());
    }

    /**
     * Routes RPC over the given {@link HttpClient} — supply one built with an {@code SSLContext} to
     * run RPC over TLS (and pick up its timeout / HTTP-2 configuration), so it shares the transport's
     * TLS with the streaming path.
     */
    public HessianRpcClient(URI base, HttpClient http) {
        this(base, HessianDomainSerializerFactory.serializerFactory(), http);
    }

    private HessianRpcClient(URI base, SerializerFactory serializers, HttpClient http) {
        // Always our own connection factory, never Hessian's URLConnection stack. Not only for TLS: it is the
        // only place a request header can be added, and a guarded RPC port refuses a call that carries no
        // X-Session-Id. A client that could not set one could not talk to a secured node at all.
        this(base, serializers, new JavaNetHessianConnectionFactory(http));
    }

    /** Over a connection factory shared with the other routes, so one session binding reaches them all. */
    HessianRpcClient(URI base, SerializerFactory serializers, JavaNetHessianConnectionFactory connections) {
        this.connections = connections;
        this.proxy = HessianProxies.create(RepositoryEndpoint.class, base, serializers, connections);
    }

    /**
     * Presents {@code sessionId} — a {@code SessionId} from the JSON port's {@code login} — on every subsequent
     * call, which is what a guarded Hessian port requires; {@code null} clears it. The counterpart of
     * {@code RepositoryHttpClient.useSession}, and the same session value: one login serves every port a node
     * opens. Without it a secured port answers every call with {@code AuthenticationException}.
     */
    public HessianRpcClient useSession(String sessionId) {
        connections.headers(sessionId == null ? Map.of() : Map.of(TransportHeaders.SESSION, sessionId));
        return this;
    }

    @Override
    public Version commit(String projectId, String branch, VersionId expectedBase,
                          ChangePackage changePackage, LogMessage log, String owner) {
        return proxy.commit(projectId, branch, expectedBase, changePackage, log, owner);
    }

    // No token-carrying override, and THIS CLASS IS WHY THE DEFAULT IS SAFE TO OMIT. A skeleton serves only an
    // interface's declared methods, so commit(...,CommitToken) is not on the wire. Here that is harmless: the
    // default resolves against this object and falls through to the six-argument commit above, dropping the
    // token (so an idempotent retry is not de-duplicated — HybridRepositoryClient's streaming wire carries it).
    //
    // On a BARE Hessian proxy it is not harmless. Java routes a default method on a dynamic proxy through the
    // InvocationHandler, so the call is dispatched remotely to a method the skeleton has no mapping for and the
    // reply decodes as garbage. Every SynchronizationController commit takes that overload, so handing a caller
    // the raw proxy breaks the commit path outright. Anything exposing a RepositoryEndpoint over Hessian must
    // therefore hand out this class, not the proxy it wraps.

    @Override
    public VersionId headOf(String projectId, String branch) {
        return proxy.headOf(projectId, branch);
    }

    @Override
    public List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
        return proxy.getChanges(projectId, from, to);
    }

    @Override
    public LockToken acquireLock(String projectId, String owner) {
        return proxy.acquireLock(projectId, owner);
    }

    @Override
    public void releaseLock(String projectId, LockToken token) {
        proxy.releaseLock(projectId, token);
    }
}
