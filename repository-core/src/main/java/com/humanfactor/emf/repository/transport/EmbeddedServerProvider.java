package com.humanfactor.emf.repository.transport;

import com.humanfactor.emf.repository.api.RepositoryEndpoint;

import com.humanfactor.emf.repository.resilience.ReloadableSslContext;

/**
 * SPI for an <b>optional embedded transport server</b> — a way to expose a {@link RepositoryEndpoint} over an
 * extra wire the core does not itself serve (ADR 0001). The node's launcher boots the built-in JSON ports
 * directly; an optional binding like the Hessian RPC port (in {@code repository-transport-hessian}) registers a
 * provider via {@code META-INF/services}, so {@code ServerLauncher} can stand it up without the server tier
 * depending on the binding. Absent the binding, a node configured to open that port fails fast with a clear
 * message rather than pulling the transport into every deployment.
 *
 * <p>The surface is an {@link EndpointResolver}, not an endpoint: the port authenticates each caller and serves
 * them the endpoint their credential earns. That is the difference between this being another way into the
 * guarded repository and it being a way around the guard — see {@link EndpointResolver} for why the shape is
 * the way it is.
 */
public interface EmbeddedServerProvider {

    /**
     * Starts the server on {@code port} (0 = ephemeral); {@code tls} null = plaintext. Each request's credential
     * is put to {@code endpoints}, and the endpoint that comes back serves that one call; {@code policy} carries
     * the edge controls the binding is expected to apply before it gets that far.
     *
     * <p>{@link ReloadableSslContext} rather than a bare {@code SSLContext}: a certificate is rotated on the
     * node, not on one port, so a binding handed a fixed context is a port that quietly needs a restart on every
     * rotation while the others do not.
     */
    Handle start(EndpointResolver endpoints, EmbeddedServerPolicy policy, int port, ReloadableSslContext tls);

    /** A started embedded server: its bound port and a stop hook. */
    interface Handle {
        int port();

        void stop();
    }
}
