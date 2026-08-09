package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.transport.hessian.client.RemoteRepositoryService;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import java.net.URI;
import java.security.NoSuchAlgorithmException;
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
            case HESSIAN -> RemoteRepositoryService.of(uri());
            case IN_PROCESS -> throw new UnsupportedOperationException(
                "IN_PROCESS endpoint is supplied directly, not built from ServerInfo");
        };
    }

    private static SSLContext defaultTls() {
        try {
            return SSLContext.getDefault();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("no default TLS context", e);
        }
    }
}
