package com.humanfactor.emf.repository.transport.hessian.server;

import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.transport.EmbeddedServerProvider;

import javax.net.ssl.SSLContext;

/**
 * Registers the embedded Jetty/Hessian RPC server through the core {@link EmbeddedServerProvider} SPI, so
 * {@code ServerLauncher} can open the optional Hessian port without the server tier depending on this module.
 * Discovered via {@code META-INF/services}.
 */
public final class HessianEmbeddedServerProvider implements EmbeddedServerProvider {

    @Override
    public Handle start(RepositoryEndpoint endpoint, int port, SSLContext tls) {
        JettyHessianServer server = tls == null
                ? new JettyHessianServer(endpoint, port)
                : new JettyHessianServer(endpoint, port, tls);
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
