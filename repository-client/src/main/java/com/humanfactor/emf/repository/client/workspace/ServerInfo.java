package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.transport.RemoteEndpointProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import java.net.URI;
import java.security.NoSuchAlgorithmException;
import java.util.ServiceLoader;
import javax.net.ssl.SSLContext;

/**
 * Immutable connection descriptor for a remote Vellum server (spec §4.3).
 * Carries no secret — credentials live in the CredentialStore (spec §13).
 */
public record ServerInfo(String id, String host, int port, Protocol protocol, String repository) {

    public ServerRef ref() { return new ServerRef(id); }

    /** The base URI {@code https://host:port[/repo]} the transport client is built on (spec §4.3). */
    public URI uri() {
        String path = (repository == null || repository.isBlank()) ? "" : "/" + repository;
        return URI.create("https://" + host + ":" + port + path);
    }

    /** Build the transport client for this server using the default (cert-validating) TLS (spec §4.3, §13.6). */
    public RepositoryEndpoint endpoint() {
        return endpoint(defaultTls());
    }

    /** Build the transport client with an explicit {@link SSLContext} (spec §4.3). */
    public RepositoryEndpoint endpoint(SSLContext tls) {
        return switch (protocol) {
            case HTTPS -> RepositoryHttpClient.https(uri(), tls);
            // The Hessian (and any other optional) wire is resolved through the RemoteEndpointProvider SPI, so
            // the client tier never depends on the binding — a deployment opts in by putting
            // repository-transport-hessian on the classpath (spec §3.2; ADR 0001, transport-hessian module).
            case HESSIAN -> remoteBinding(protocol.name()).connect(uri(), tls);
            case IN_PROCESS -> throw new UnsupportedOperationException(
                "IN_PROCESS endpoint is supplied directly, not built from ServerInfo");
        };
    }

    private static RemoteEndpointProvider remoteBinding(String protocol) {
        return ServiceLoader.load(RemoteEndpointProvider.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(p -> p.protocol().equals(protocol))
                .findFirst()
                .orElseThrow(() -> new UnsupportedOperationException(
                        "no transport binding for protocol " + protocol
                                + " — is repository-transport-" + protocol.toLowerCase() + " on the classpath?"));
    }

    private static SSLContext defaultTls() {
        try {
            return SSLContext.getDefault();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("no default TLS context", e);
        }
    }
}
