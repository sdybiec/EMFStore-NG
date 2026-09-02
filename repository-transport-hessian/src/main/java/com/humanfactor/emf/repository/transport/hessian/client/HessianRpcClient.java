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
        this.connections = new JavaNetHessianConnectionFactory(http);

        HessianProxyFactory factory = new HessianProxyFactory();
        factory.setSerializerFactory(serializers); // domain serializers + type-allowlist guard
        factory.setConnectTimeout(5_000);
        factory.setReadTimeout(30_000);
        factory.setConnectionFactory(connections);
        // Force Hessian's lazy connection-factory initialisation onto this (single) constructing thread.
        //
        // HessianProxyFactory.getConnectionFactory() in hessian 4.0.66 is an unsynchronized lazy init over a
        // non-volatile field, and it publishes the factory *before* wiring it:
        //
        //     if (_connFactory == null) {
        //         _connFactory = createHessianConnectionFactory();   // visible to other threads from here
        //         _connFactory.setHessianProxyFactory(this);         // ... but only wired here
        //     }
        //
        // One proxy is created here and then shared by callers, so two threads making their first calls
        // concurrently can race that window: the second reads a non-null factory whose _proxyFactory is still
        // null and dies in HessianURLConnectionFactory.open with an NPE on getConnectTimeout(). Completing the
        // initialisation before the proxy escapes this constructor closes the window — no other thread can
        // observe the half-built state, because no other thread has the client yet.
        factory.getConnectionFactory();
        try {
            this.proxy = (RepositoryEndpoint) factory.create(RepositoryEndpoint.class, base.toString());
        } catch (MalformedURLException e) {
            throw new TransportException("bad Hessian RPC endpoint " + base, e);
        }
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

    // No token-carrying override: the Hessian RPC skeleton dispatches the interface's declared methods and
    // does not resolve the commit(...,CommitToken) default over the proxy, so an idempotent (tokened) sync
    // commit is routed over the streaming wire by HybridRepositoryClient instead. Left to the interface
    // default here (which drops the token) for the rare direct RPC caller.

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
