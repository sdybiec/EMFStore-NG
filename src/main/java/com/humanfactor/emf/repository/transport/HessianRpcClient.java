package com.humanfactor.emf.repository.transport;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.server.LockManager.LockToken;
import com.humanfactor.emf.repository.server.RepositoryEndpoint;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import com.caucho.hessian.client.HessianProxyFactory;
import com.caucho.hessian.io.SerializerFactory;

import java.net.MalformedURLException;
import java.net.URI;
import java.util.List;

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

    public HessianRpcClient(URI base) {
        this(base, HessianDomainSerializerFactory.serializerFactory());
    }

    public HessianRpcClient(URI base, SerializerFactory serializers) {
        HessianProxyFactory factory = new HessianProxyFactory();
        factory.setSerializerFactory(serializers); // domain serializers + type-allowlist guard
        factory.setConnectTimeout(5_000);
        factory.setReadTimeout(30_000);
        try {
            this.proxy = (RepositoryEndpoint) factory.create(RepositoryEndpoint.class, base.toString());
        } catch (MalformedURLException e) {
            throw new TransportException("bad Hessian RPC endpoint " + base, e);
        }
    }

    @Override
    public Version commit(String projectId, String branch, VersionId expectedBase,
                          ChangePackage changePackage, LogMessage log, String owner) {
        return proxy.commit(projectId, branch, expectedBase, changePackage, log, owner);
    }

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
