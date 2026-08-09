package com.humanfactor.emf.repository.transport;

import com.humanfactor.emf.repository.api.RepositoryEndpoint;

import javax.net.ssl.SSLContext;
import java.net.URI;

/**
 * SPI for an <b>optional client-side transport binding</b> — a way to connect to a remote repository over a wire
 * protocol the core does not itself carry (ADR 0001). The JDK HTTP/JSON client is built in; a binding like the
 * Hessian one (in the optional {@code repository-transport-hessian} module) registers a provider for its
 * protocol via {@code META-INF/services}, so a {@code ServerInfo} can build the right {@link RepositoryEndpoint}
 * without the client tier ever depending on the binding. Absent the binding on the classpath, that protocol is
 * simply unavailable — which is the point of keeping it optional.
 */
public interface RemoteEndpointProvider {

    /** The protocol id this provider serves, matched against {@code Protocol.name()} (e.g. {@code "HESSIAN"}). */
    String protocol();

    /** Connects to the repository at {@code base}, using {@code tls} where the protocol negotiates TLS. */
    RepositoryEndpoint connect(URI base, SSLContext tls);
}
