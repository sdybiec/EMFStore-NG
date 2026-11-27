package com.humanfactor.emf.repository.transport.http.server;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/**
 * The routes a request is counted against are the API contract's paths, and only those (Sonoteca D-1034).
 *
 * <p>{@code vellum_http_route_requests_total} labels each request with its route, so the set has two ways to go
 * wrong. A route the contract gains and this set does not reads as {@code other}, and the operator asking which
 * route a client uses learns nothing. A label taken from the request instead of from the set lets any caller mint
 * series by inventing paths.
 */
class CountedRoutesAreTheContractsTest {

    /** The paths the edge answers before it counts, so that monitoring and probes do not perturb the count. */
    private static final Set<String> UNCOUNTED = Set.of("/metrics", "/healthz", "/readyz");

    @Test
    void areEveryPathTheContractDocumentsButTheThreeAnsweredUncounted() throws Exception {
        String spec = Files.readString(
                com.humanfactor.emf.repository.server.TestRepoRoot.get().resolve("deploy/api/openapi.yaml"));
        Set<String> documented = new TreeSet<>();
        Matcher path = Pattern.compile("(?m)^  (/[^:\\s]*):\\s*$").matcher(spec);
        while (path.find()) {
            documented.add(path.group(1));
        }
        documented.removeAll(UNCOUNTED);

        assertEquals(documented, new TreeSet<>(RepositoryHttpServer.COUNTED_ROUTES));
    }

    @Test
    void aProjectsRouteIsItsTemplateWhateverTheProjectIsCalled() {
        assertEquals("/projects/{projectId}/checkout-binary",
                RepositoryHttpServer.routeOf(new String[] {"projects", "library", "checkout-binary"}));
        assertEquals("/projects/{projectId}/exportHistory",
                RepositoryHttpServer.routeOf(new String[] {"projects", "another", "exportHistory"}));
        assertEquals("/blobs/{hash}", RepositoryHttpServer.routeOf(new String[] {"blobs", "ab12"}));
        assertEquals("/login", RepositoryHttpServer.routeOf(new String[] {"login"}));
    }

    @Test
    void anyPathTheContractDoesNotHaveIsOther() {
        for (String[] invented : new String[][] {
                {"projects", "p", "made-up"}, {"projects", "p", "checkout", "more"}, {"wp-admin"}, {""},
                {"blobs", "a", "b"}, {"projects", "p"}}) {
            assertEquals(RepositoryHttpServer.OTHER_ROUTE, RepositoryHttpServer.routeOf(invented),
                    String.join("/", invented));
        }
    }
}
