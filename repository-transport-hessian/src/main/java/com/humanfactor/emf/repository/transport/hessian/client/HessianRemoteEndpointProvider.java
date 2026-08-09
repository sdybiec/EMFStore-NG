package com.humanfactor.emf.repository.transport.hessian.client;

import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.transport.RemoteEndpointProvider;

import javax.net.ssl.SSLContext;
import java.net.URI;

/**
 * Registers the Hessian binary-RPC wire as a client-side transport ({@code "HESSIAN"}) through the core
 * {@link RemoteEndpointProvider} SPI, so a {@code ServerInfo} can build a {@link RemoteRepositoryService} without
 * the client tier depending on this module. Discovered via {@code META-INF/services}.
 */
public final class HessianRemoteEndpointProvider implements RemoteEndpointProvider {

    @Override
    public String protocol() {
        return "HESSIAN";
    }

    @Override
    public RepositoryEndpoint connect(URI base, SSLContext tls) {
        return RemoteRepositoryService.of(base);
    }
}
