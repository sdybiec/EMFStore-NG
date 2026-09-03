package com.humanfactor.emf.repository.transport.hessian.server;

import com.humanfactor.emf.repository.transport.EmbeddedServerPolicy;
import com.humanfactor.emf.repository.transport.EmbeddedServerProvider;
import com.humanfactor.emf.repository.transport.EndpointResolver;

import com.humanfactor.emf.repository.resilience.ReloadableSslContext;

/**
 * Registers the embedded Jetty/Hessian RPC server through the core {@link EmbeddedServerProvider} SPI, so
 * {@code ServerLauncher} can open the optional Hessian port without the server tier depending on this module.
 * Discovered via {@code META-INF/services}.
 */
public final class HessianEmbeddedServerProvider implements EmbeddedServerProvider {

    @Override
    public Handle start(EndpointResolver endpoints, EmbeddedServerPolicy policy, int port,
                        ReloadableSslContext tls) {
        JettyHessianServer server = tls == null
                ? new JettyHessianServer(endpoints, policy, port)
                : new JettyHessianServer(endpoints, policy, port, tls);
        server.start();
        return new Handle() {
            @Override
            public int port() {
                return server.port();
            }

            @Override
            public void stop() {
                server.stop();
            }
        };
    }
}
