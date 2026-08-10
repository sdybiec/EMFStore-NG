package com.humanfactor.emf.repository.clientkit.server;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Decides whether a launched server is ready to serve (drill-down {@code vellum-rcp-local-server-and-acl.md},
 * Part A): the controller polls this after launch until it returns {@code true} or the attempt budget is
 * exhausted. The default binding scrapes the unauthenticated {@code /readyz} endpoint; tests supply a fake.
 */
@FunctionalInterface
public interface ReadinessProbe {

    boolean isReady(URI baseUri);

    /**
     * Production binding: {@code GET baseUri/readyz} with a short timeout, treating any 2xx as ready and any
     * exception (connection refused while the port is still coming up, timeout) as not-ready.
     */
    static ReadinessProbe httpReadyz() {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        return baseUri -> {
            try {
                HttpRequest request = HttpRequest.newBuilder(baseUri.resolve("/readyz"))
                        .timeout(Duration.ofSeconds(2))
                        .GET()
                        .build();
                HttpResponse<Void> response = http.send(request, HttpResponse.BodyHandlers.discarding());
                int code = response.statusCode();
                return code >= 200 && code < 300;
            } catch (Exception e) {
                return false;
            }
        };
    }
}
