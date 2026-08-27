package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The two OpenAPI documents must name every route their server dispatches, and no route it does not.
 *
 * <p>These are the only artefacts in this repository that describe behaviour to people <em>outside</em> it —
 * a client generated from {@code openapi.yaml} is code someone else ships. When the audit sweep first compared
 * them to the dispatch tables, both were incomplete and neither said so:
 *
 * <ul>
 *   <li>{@code openapi.yaml} declared 21 routes of 33. Missing: project {@code delete} (destructive, and the
 *       only route that takes a confirmation), {@code acl} (who can read the project), {@code tags},
 *       {@code exportHistory}/{@code importHistory} (bulk data in and out), {@code contentType},
 *       {@code metamodelContent}, {@code GET /projects}, the {@code events} SSE stream, the
 *       {@code /metamodels} catalog, and {@code /stream-tickets} — which mints the credential the browser
 *       tiers authenticate their streams with.</li>
 *   <li>{@code admin-openapi.yaml} omitted the whole {@code /admin/users} family — create, delete, reset
 *       password, enable/disable, list, and the one self-service route on the server — plus
 *       {@code /admin/events} and the {@code /ui} alias. Its own summary listed three of the eleven
 *       subsystems it covers.</li>
 * </ul>
 *
 * <p>Nothing was <em>wrong</em> in either file, which is why nothing caught it: an incomplete contract reads
 * exactly like a complete one. Both directions are checked here, because a route deleted from the server and
 * left in the contract is the worse failure — it is a promise to a client that now 404s.
 *
 * <p><b>What this does not check.</b> Matching is on path segments, not on methods, parameters or schemas: it
 * catches a missing or vanished <em>endpoint</em>, not a {@code POST} documented where the server accepts only
 * {@code GET}. The segment set is derived from the dispatch source by pattern, so a server that starts routing
 * some other way would silently shrink it — {@link #theDispatchTablesParseIntoRoutes()} exists to fail loudly
 * if that ever happens, rather than letting this test quietly pass on an empty set.
 */
class OpenApiCoverageTest {

    private record Contract(String label, Path dispatch, Path spec, int minimumRoutes) { }

    private static final String SERVERS =
            "repository-server/src/main/java/com/humanfactor/emf/repository/transport/http/server/";

    private static final List<Contract> CONTRACTS = List.of(
            new Contract("repository API",
                    Path.of(SERVERS + "RepositoryHttpServer.java"), Path.of("deploy/api/openapi.yaml"), 25),
            new Contract("admin API",
                    Path.of(SERVERS + "AdminHttpServer.java"), Path.of("deploy/api/admin-openapi.yaml"), 25));

    /** {@code case "share":} and {@code case "suspend" ->} — both switch forms the servers use. */
    private static final Pattern SWITCH_CASE = Pattern.compile("case \"([a-zA-Z-]+)\"\\s*(?::|->)");

    /** {@code p[2].equals("events")} — segment tests, under whatever the local array is called. */
    private static final Pattern SEGMENT_TEST = Pattern.compile("\\w+\\[\\d+]\\.equals\\(\"([a-zA-Z-]+)\"\\)");

    /** A path segment a route can actually be addressed by — lowercase-initial, no separators. */
    private static final Pattern ROUTE_SEGMENT = Pattern.compile("[a-z][a-zA-Z-]*");

    @Test void everyDispatchedRouteIsInTheContract() {
        List<String> undocumented = new ArrayList<>();
        for (Contract c : CONTRACTS) {
            for (String route : diff(dispatchedRoutes(c), declaredRoutes(c))) {
                undocumented.add(c.label() + ": the server routes \"" + route + "\", the contract never mentions it");
            }
        }
        assertTrue(undocumented.isEmpty(),
                undocumented.size() + " route(s) are served but undocumented. These files are what someone "
                        + "outside this repository generates a client from, and an incomplete contract reads "
                        + "exactly like a complete one:\n  " + String.join("\n  ", undocumented));
    }

    @Test void everyContractRouteIsActuallyServed() {
        List<String> phantom = new ArrayList<>();
        for (Contract c : CONTRACTS) {
            for (String route : diff(declaredRoutes(c), dispatchedRoutes(c))) {
                phantom.add(c.label() + ": the contract declares \"" + route + "\", the server dispatches nothing "
                        + "by that name");
            }
        }
        assertTrue(phantom.isEmpty(),
                "the contract promises " + phantom.size() + " route(s) that no longer exist — the worse "
                        + "direction, because a generated client calls them and gets a 404:\n  "
                        + String.join("\n  ", phantom));
    }

    /**
     * The route sets are recovered from source by pattern. If a server is rewritten to dispatch some other way
     * the patterns stop matching, both tests above pass vacuously, and the contracts drift unwatched — so the
     * floor is asserted rather than assumed.
     */
    @Test void theDispatchTablesParseIntoRoutes() {
        for (Contract c : CONTRACTS) {
            Set<String> dispatched = dispatchedRoutes(c);
            assertTrue(dispatched.size() >= c.minimumRoutes(),
                    c.label() + ": only " + dispatched.size() + " route(s) were recovered from "
                            + c.dispatch().getFileName() + ", expected at least " + c.minimumRoutes()
                            + ". The dispatch style probably changed; update the patterns in this test, because "
                            + "until you do the coverage checks are passing on almost nothing.");
            assertTrue(declaredRoutes(c).size() >= c.minimumRoutes(),
                    c.label() + ": only " + declaredRoutes(c).size() + " path segment(s) parsed out of "
                            + c.spec().getFileName());
        }
    }

    // ---- parsing ------------------------------------------------------------------------------------------------

    private static Set<String> diff(Set<String> a, Set<String> b) {
        Set<String> only = new TreeSet<>(a);
        only.removeAll(b);
        return only;
    }

    /** The literal segments the server branches on. */
    private static Set<String> dispatchedRoutes(Contract c) {
        String source = read(repoRoot().resolve(c.dispatch()));
        Set<String> routes = new LinkedHashSet<>();
        for (Pattern p : List.of(SWITCH_CASE, SEGMENT_TEST)) {
            Matcher m = p.matcher(source);
            while (m.find()) {
                if (ROUTE_SEGMENT.matcher(m.group(1)).matches()) {
                    routes.add(m.group(1));
                }
            }
        }
        return routes;
    }

    /** The literal (non-templated) segments of every declared path. */
    private static Set<String> declaredRoutes(Contract c) {
        Set<String> routes = new LinkedHashSet<>();
        for (String path : pathsOf(read(repoRoot().resolve(c.spec())))) {
            for (String segment : path.split("/")) {
                if (!segment.isEmpty() && !segment.startsWith("{")
                        && ROUTE_SEGMENT.matcher(segment).matches()) {
                    routes.add(segment);
                }
            }
        }
        return routes;
    }

    /**
     * The keys under {@code paths:} — read by indentation rather than with a YAML parser, so this test adds no
     * dependency to reach two files. A path key is the only two-space-indented key that starts with a slash.
     */
    private static List<String> pathsOf(String yaml) {
        List<String> paths = new ArrayList<>();
        boolean inPaths = false;
        for (String line : yaml.split("\n", -1)) {
            if (line.startsWith("paths:")) {
                inPaths = true;
                continue;
            }
            if (inPaths && !line.isBlank() && !line.startsWith(" ")) {
                break;                                   // a new top-level key ends the paths block
            }
            if (inPaths && line.startsWith("  /") && line.stripTrailing().endsWith(":")) {
                paths.add(line.strip().substring(0, line.strip().length() - 1));
            }
        }
        return paths;
    }

    // ---- the filesystem -----------------------------------------------------------------------------------------

    private static Path repoRoot() {
        try {
            // …/repository-integration-tests/target/test-classes → the repo root is three parents up.
            Path testClasses = Path.of(
                    OpenApiCoverageTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return testClasses.getParent().getParent().getParent();
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException("cannot locate the test-classes directory", e);
        }
    }

    private static String read(Path p) {
        try {
            return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + p, e);
        }
    }
}
