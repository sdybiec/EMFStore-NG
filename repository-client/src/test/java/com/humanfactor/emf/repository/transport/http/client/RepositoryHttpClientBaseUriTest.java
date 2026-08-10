package com.humanfactor.emf.repository.transport.http.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URI;
import java.net.http.HttpClient;
import org.junit.jupiter.api.Test;

/**
 * The {@link RepositoryHttpClient#baseUri()} read accessor reports back exactly the base URI the client was built
 * on, so a diagnostic surface (the M10 Server Status view) can derive sibling endpoints — the unauthenticated
 * {@code /metrics} scrape and an {@link AdminHttpClient} — on the same server without re-deriving the address.
 */
final class RepositoryHttpClientBaseUriTest {

    @Test
    void reportsTheBaseUriItWasBuiltOn() {
        URI base = URI.create("https://vellum.example:8443/team-a");
        RepositoryHttpClient client = new RepositoryHttpClient(base, HttpClient.newHttpClient());
        assertEquals(base, client.baseUri());
    }

    @Test
    void carriesThroughTheHttpsFactory() throws Exception {
        URI base = URI.create("https://localhost:9443");
        RepositoryHttpClient client = RepositoryHttpClient.https(base, javax.net.ssl.SSLContext.getDefault());
        assertEquals(base, client.baseUri());
    }
}
