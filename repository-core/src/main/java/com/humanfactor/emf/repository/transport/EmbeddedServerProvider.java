package com.humanfactor.emf.repository.transport;

import com.humanfactor.emf.repository.api.RepositoryEndpoint;

import javax.net.ssl.SSLContext;

/**
 * SPI for an <b>optional embedded transport server</b> — a way to expose a {@link RepositoryEndpoint} over an
 * extra wire the core does not itself serve (ADR 0001). The node's launcher boots the built-in JSON ports
 * directly; an optional binding like the Hessian RPC port (in {@code repository-transport-hessian}) registers a
 * provider via {@code META-INF/services}, so {@code ServerLauncher} can stand it up without the server tier
 * depending on the binding. Absent the binding, a node configured to open that port fails fast with a clear
 * message rather than pulling the transport into every deployment.
 */
public interface EmbeddedServerProvider {

    /** Starts the server exposing {@code endpoint} on {@code port} (0 = ephemeral); {@code tls} null = plaintext. */
    Handle start(RepositoryEndpoint endpoint, int port, SSLContext tls);

    /** A started embedded server: its bound port and a stop hook. */
    interface Handle {
        int port();

        void stop();
    }
}
