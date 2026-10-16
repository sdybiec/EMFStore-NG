package com.humanfactor.emf.repository.transport.http.server;

import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the OpenAPI spec against drift (production-readiness PROD-13): every route the
 * {@link RepositoryHttpServer} actually exposes must be documented in {@code deploy/api/openapi.yaml}, so a
 * new route cannot ship undocumented. The expected set mirrors the server's {@code route}/{@code dispatch0}
 * switch — update both together.
 */
class OpenApiSpecTest {

    // The route paths RepositoryHttpServer serves (path templates as they appear in the spec).
    private static final List<String> ROUTES = List.of(
            "/login",
            "/logout",
            "/projects/{projectId}/share",
            "/projects/{projectId}/checkout",
            "/projects/{projectId}/checkoutVersion",
            "/projects/{projectId}/checkout-stream",
            "/projects/{projectId}/checkoutVersion-stream",
            "/projects/{projectId}/head",
            "/projects/{projectId}/metamodel",
            "/projects/{projectId}/conformanceSchema",
            "/projects/{projectId}/validate",
            "/projects/{projectId}/commit",
            "/projects/{projectId}/commit-stream",
            "/projects/{projectId}/changes",
            "/projects/{projectId}/history",
            "/projects/{projectId}/branches",
            "/projects/{projectId}/lock",
            "/projects/{projectId}/unlock",
            "/blobs",
            "/blobs/{hash}",
            "/metrics",
            "/healthz",
            "/readyz");

    @Test
    void everyServerRouteIsDocumented() throws Exception {
        String spec = Files.readString(com.humanfactor.emf.repository.server.TestRepoRoot.get().resolve("deploy/api/openapi.yaml"));
        assertTrue(spec.startsWith("openapi: 3"), "not an OpenAPI 3 document");
        for (String route : ROUTES) {
            // Each path key appears as "  <route>:" under paths:.
            assertTrue(spec.contains("\n  " + route + ":"),
                    "OpenAPI spec is missing a documented path for server route: " + route);
        }
    }

    @Test
    void documentsTheErrorStatusMap() throws Exception {
        // The client reconstructs typed exceptions from these statuses; the spec must show them.
        String spec = Files.readString(com.humanfactor.emf.repository.server.TestRepoRoot.get().resolve("deploy/api/openapi.yaml"));
        for (String status : List.of("401", "402", "403", "409", "413", "422", "423", "429", "503")) {
            assertTrue(spec.contains("\"" + status + "\""), "OpenAPI spec does not document HTTP " + status);
        }
    }
}
