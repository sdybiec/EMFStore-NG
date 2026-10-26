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
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every route the server dispatches is reached by each shipped client, or is listed here with a reason.
 *
 * <p><b>The axis this exists for.</b> {@link OpenApiCoverageTest} compares the dispatch tables to the OpenAPI
 * documents in both directions, and is thorough — but it compares the server to its <em>contract</em>, never to
 * its <em>clients</em>. A route can be dispatched, documented, called by one client and reached by no other, and
 * every existing check stays green.
 *
 * <p><b>What counts as reaching a route.</b> A path-position mention in client source: a literal beginning
 * {@code "/route}, or a segment following an interpolation, {@code }/route}. Comments are stripped first, so a
 * javadoc that merely names {@code GET /projects/{id}/history} does not count as wiring it — that specific
 * false pass is what the stripping is for. The rule is deliberately generous otherwise: it proves the client
 * <em>names</em> the route, not that it calls it correctly.
 *
 * <p><b>What the route check cannot see, established by trying it.</b> The defect that prompted this test —
 * {@code RepositoryEndpoint} having no {@code history} method, so no browser branch verb worked against a real
 * server — would <em>not</em> have been caught by {@link #everyServerRouteIsReachedOrExplained()}. Deleting the
 * method again and re-running leaves it green. The reason is worth recording, because it is a finding in its
 * own right: <b>the browser package has two HTTP surfaces</b>. {@code RepositoryEndpoint} serves the
 * offline-sync loop, {@code gateways.ts} serves project administration, and they overlap — {@code gateways.ts}
 * was already calling {@code /projects/&#123;id&#125;/history} for the history view. At package granularity the
 * route was never missing. It was missing from the one surface that needed it, while a sibling module had it,
 * and neither is authoritative over the other.
 *
 * <p><b>A third blind spot, found the same way.</b> A route can be dispatched, documented, named by every client
 * — and still unreachable in production, because the server routes it only when an optional component is wired and
 * the shipped launcher never wires one. That was true of {@code /blobs} until {@code vellum.blob.dir} was added:
 * {@code RepositoryHttpServer} routes the attachment endpoints only behind {@code withBlobStore}, the
 * desktop-embedded {@code LocalServer} called it, and {@code ServerLauncher} — the entry point of the dist the SPA
 * and the packaged desktop both run — did not, so an upload got {@code no route: POST /blobs}. This test was green
 * throughout: the route is in the dispatch table and the browser client names it. What it cannot see is whether the
 * shipped launcher turns it on, which is a property of neither the route table nor the client.
 *
 * <p>So route coverage is the wrong granularity for that class, and
 * {@link #everySeamMemberHasAProductionImplementation()} is the right one: it compares a seam interface to the
 * implementation that is supposed to satisfy it, which is where a declared-but-absent capability actually
 * lives. Between them the two checks cover "no client names this route" and "the production implementation is
 * behind its own interface". Neither can see a route that is named but called wrongly; the conformance TCK is
 * the tool for that, and the browser-storage and multi-process tiers scenarios for cross-cutting client state that no interface describes.
 *
 * <p><b>Why the exclusions are split in two.</b> Before this test there was no file anywhere recording that a
 * route was <em>deliberately</em> absent from a client, which left every gap indistinguishable from an
 * oversight. {@link #NOT_APPLICABLE} is a decision — this client should never call this route, and why.
 * {@link #KNOWN_GAPS} is a debt — it should, and does not yet. Both are asserted in both directions, so a gap
 * that gets closed fails until it is removed from the list and an exclusion naming a route that no longer
 * exists fails too. A list that can only be appended to is a list that stops being true.
 */
class ClientRouteParityTest {

    private static final String DISPATCH =
            "repository-server/src/main/java/com/humanfactor/emf/repository/transport/http/server/RepositoryHttpServer.java";

    /** Routes a client is right never to call, and the reason it is right. */
    private static final Map<String, Map<String, String>> NOT_APPLICABLE = Map.of(
            "Java client", Map.of(
                    "healthz", "a liveness probe for orchestrators and load balancers, not a client operation",
                    "readyz", "a readiness probe; start-up scripts and the browser harnesses poll it, a client library does not",
                    "metrics", "the Prometheus scrape endpoint, for an operator's collector",
                    "stream-tickets",
                    "browser-only by construction: EventSource and WebSocket cannot set request headers (ADR 0015 phase 0.2), "
                            + "so a browser mints a short-lived ticket and passes it as ?ticket=. The Java client sets its "
                            + "X-Session-Id header on the stream directly and has no use for one."),
            "browser client", Map.of(
                    "healthz", "a liveness probe for orchestrators and load balancers, not an SPA operation",
                    "metrics", "the Prometheus scrape endpoint, for an operator's collector",
                    "exportHistory",
                    "bulk history transfer, used by the CLI for migration and backup. An SPA moves a project by sharing and "
                            + "syncing it, not by shipping a whole history as one payload.",
                    "importHistory", "the ingest half of the bulk transfer above; same reasoning"));

    /**
     * Routes a client ought to reach and does not — listed rather than silently tolerated, and asserted to still
     * be missing so the list cannot outlive the debt.
     *
     * <p><b>Currently empty, and that is a result rather than a default.</b> The sweep this test was written from
     * found four on the browser client: the two streaming-checkout routes, and the two metamodel routes. Each was
     * recorded here with its consequence, and each was closed by building the client verb, binding it in the
     * conformance contract, and deleting the entry — which {@link #everyRecordedGapIsStillAGap()} forces, since a
     * closed gap left on the list fails. An empty map means every route the server dispatches is either reached by
     * both clients or explained in {@link #NOT_APPLICABLE}.
     */
    private static final Map<String, Map<String, String>> KNOWN_GAPS = Map.of(
            "Java client", Map.of(),
            // The browser's stateDigest gap is CLOSED, and the way it closed is the reason this list is asserted
            // in both directions. It read: "blocked on the transpiled-engine parity §4 of that note requires,
            // and closing that closes this." That parity now holds — the engine carries a transpiled SHA-256 and
            // the canonical form stopped depending on either runtime's formatters — so the browser computes the
            // identical digest, WorkspaceHost.verifyAgainstServer compares it, and this entry had to go or the
            // test would fail for naming a route that is now reached.
            "browser client", Map.of(
                    "checkout-partition",
                    "one partition of a branch head, which a memory-constrained client wants MORE than a rich "
                            + "one -- which is exactly why NOT_APPLICABLE would be a rationalisation here. The "
                            + "route is reachable over this client's transport and the gap is not transport: a "
                            + "client holding one partition holds dangling references out of it, and neither "
                            + "client has the fault-in layer that resolves them (step 4 of "
                            + "partition-scoped-reads.md, which does not exist on either side). Wiring the call "
                            + "before that layer would ship a checkout whose result cannot be navigated, so this "
                            + "waits on step 4 rather than on anything here. A debt with a named blocker",
                    "historyChain",
                    "the browser tier has no history-chain verification yet. It could: the chain folds from the "
                            + "operations it already applies, over the same WireCodec encoding the transpiled "
                            + "engine has. A debt rather than a decision — the failure option D catches is a "
                            + "TRANSPORT failure, and the browser's transport carries operations over the widest "
                            + "variety of networks of any tier here.",
                    "canonicalForm",
                    "the browser has the same 'drifted, but where?' problem and the same remedy would work: "
                            + "MergeCoreBundle already exposes canonicalFormJson, so the tier can canonicalise its "
                            + "OWN state — what it cannot do is fetch the server's side to compare against, which "
                            + "is the half that separates 'this replica is corrupt' from 'the transport altered "
                            + "something'. Recorded as a debt rather than a decision on purpose: the route was "
                            + "built for operators, and the tempting entry here was NOT_APPLICABLE on the grounds "
                            + "that a browser is not an operator. That would be the false decision this list "
                            + "exists to prevent — the browser's DriftCheck reports 'drifted' and then has nothing "
                            + "further to say, which is the exact complaint the route was added to answer."));

    private record Client(String label, List<Path> sources, int minimumReached) { }

    private static List<Client> clients() {
        return List.of(
                new Client("Java client",
                        List.of(Path.of("repository-client/src/main/java/com/humanfactor/emf/repository/"
                                + "transport/http/client/RepositoryHttpClient.java")),
                        25),
                new Client("browser client", sourcesUnder(Path.of("vellum-client-web/src"), ".ts"), 20));
    }

    /** {@code case "share":} and {@code case "suspend" ->} — the switch forms the server dispatches with. */
    private static final Pattern SWITCH_CASE = Pattern.compile("case \"([a-zA-Z-]+)\"\\s*(?::|->)");

    /** {@code p[2].equals("events")} — segment tests, under whatever the local array is called. */
    private static final Pattern SEGMENT_TEST = Pattern.compile("\\w+\\[\\d+]\\.equals\\(\"([a-zA-Z-]+)\"\\)");

    /** A path segment opening a literal: {@code "/commit}, {@code `/projects}. */
    private static final Pattern LITERAL_PATH = Pattern.compile("[\"`]/([a-zA-Z-]+)");

    /** A path segment following an interpolation or concatenation: {@code ${id}/history}. */
    private static final Pattern INTERPOLATED_PATH = Pattern.compile("}/([a-zA-Z-]+)");

    @Test void everyServerRouteIsReachedOrExplained() {
        List<String> unreached = new ArrayList<>();
        Set<String> routes = dispatchedRoutes();
        for (Client c : clients()) {
            Set<String> reached = reachedRoutes(c);
            for (String route : routes) {
                if (reached.contains(route) || excluded(c, route)) continue;
                unreached.add(c.label() + ": the server dispatches \"" + route + "\", this client never names it, "
                        + "and no entry explains why");
            }
        }
        assertTrue(unreached.isEmpty(),
                unreached.size() + " route(s) are served but unreachable from a shipped client, with nothing "
                        + "recording whether that is a decision or an oversight. Wire it, or add it to "
                        + "NOT_APPLICABLE (a decision) or KNOWN_GAPS (a debt) with a reason:\n  "
                        + String.join("\n  ", unreached));
    }

    @Test void everyRecordedGapIsStillAGap() {
        List<String> closed = new ArrayList<>();
        for (Client c : clients()) {
            Set<String> reached = reachedRoutes(c);
            for (String route : KNOWN_GAPS.get(c.label()).keySet()) {
                if (reached.contains(route)) {
                    closed.add(c.label() + ": \"" + route + "\" is listed as a known gap but the client now reaches it");
                }
            }
        }
        assertTrue(closed.isEmpty(),
                closed.size() + " recorded gap(s) have been closed. Delete them from KNOWN_GAPS — a debt list "
                        + "nobody removes from stops describing the debt:\n  " + String.join("\n  ", closed));
    }

    @Test void everyExclusionNamesARouteTheServerStillHas() {
        Set<String> routes = dispatchedRoutes();
        List<String> stale = new ArrayList<>();
        for (Client c : clients()) {
            for (Map<String, String> list : List.of(NOT_APPLICABLE.get(c.label()), KNOWN_GAPS.get(c.label()))) {
                for (String route : list.keySet()) {
                    if (!routes.contains(route)) {
                        stale.add(c.label() + ": \"" + route + "\" is excluded, but the server dispatches nothing "
                                + "by that name any more");
                    }
                }
            }
        }
        assertTrue(stale.isEmpty(),
                stale.size() + " exclusion(s) name a route that no longer exists. A stale exemption silently "
                        + "widens as routes are renamed:\n  " + String.join("\n  ", stale));
    }

    /**
     * A seam interface and the shipped class that implements it, with the members the class may legitimately omit.
     *
     * <p>Optional members ({@code history?()}) exist so a <em>reduced</em> endpoint can leave them out — a
     * read-only transport, a test double, a server too old to serve them. The production implementation is the
     * one thing that must be complete, and inverting that is exactly how the {@code history} defect happened:
     * the seam declared it, every fake implemented it, the real endpoint did not, and the capability guard
     * therefore only ever fired against a real server.
     */
    private record Seam(String label, Path declaration, String interfaceName, Path implementation, String className,
                        Set<String> mayOmit) { }

    private static final List<Seam> SEAMS = List.of(
            new Seam("the browser sync endpoint",
                    Path.of("vellum-client-web/src/runtime/workspace-host.ts"), "SyncEndpoint",
                    Path.of("vellum-client-web/src/endpoint.ts"), "RepositoryEndpoint",
                    Set.of()));

    @Test void everySeamMemberHasAProductionImplementation() {
        List<String> missing = new ArrayList<>();
        for (Seam s : SEAMS) {
            Set<String> declared = interfaceMembers(s);
            Set<String> implemented = classMethods(s);
            assertTrue(declared.size() >= 5,
                    s.label() + ": only " + declared.size() + " member(s) parsed out of " + s.interfaceName()
                            + "; the declaration style probably changed and this check is passing on nothing");
            for (String member : declared) {
                if (!implemented.contains(member) && !s.mayOmit().contains(member)) {
                    missing.add(s.label() + ": " + s.interfaceName() + " declares \"" + member + "\", "
                            + s.className() + " does not implement it");
                }
            }
        }
        assertTrue(missing.isEmpty(),
                missing.size() + " seam member(s) are declared but absent from the production implementation. "
                        + "An optional member is optional for reduced and fake implementations, not for the real "
                        + "one — when only the fakes have it, the tests pass and the shipped client cannot do it:\n  "
                        + String.join("\n  ", missing));
    }

    /** Member names declared by the interface, optional markers included. */
    private static Set<String> interfaceMembers(Seam s) {
        String source = stripComments(read(repoRoot().resolve(s.declaration())));
        Matcher block = Pattern.compile(
                "interface\\s+" + Pattern.quote(s.interfaceName()) + "\\s*\\{(.*?)\\n}", Pattern.DOTALL).matcher(source);
        if (!block.find()) return Set.of();
        Set<String> members = new TreeSet<>();
        Matcher m = Pattern.compile("(?m)^\\s{2}([a-zA-Z][a-zA-Z0-9]*)\\??\\(").matcher(block.group(1));
        while (m.find()) members.add(m.group(1));
        return members;
    }

    /** Method names the implementing class defines. */
    private static Set<String> classMethods(Seam s) {
        String source = stripComments(read(repoRoot().resolve(s.implementation())));
        Set<String> methods = new TreeSet<>();
        Matcher m = Pattern.compile("(?m)^\\s{2}(?:async\\s+)?([a-zA-Z][a-zA-Z0-9]*)\\(").matcher(source);
        while (m.find()) methods.add(m.group(1));
        return methods;
    }

    /**
     * Both sides are recovered from source by pattern, so a client rewritten to build URLs some other way would
     * shrink to nothing and every check above would pass vacuously. The floor is asserted rather than assumed —
     * the same trap {@link OpenApiCoverageTest#theDispatchTablesParseIntoRoutes()} guards.
     */
    @Test void theSourcesParseIntoRoutesAndCalls() {
        assertTrue(dispatchedRoutes().size() >= 25,
                "only " + dispatchedRoutes().size() + " route(s) parsed out of the dispatch table; the dispatch "
                        + "style probably changed, and until the patterns are updated this test checks almost nothing");
        for (Client c : clients()) {
            Set<String> reached = reachedRoutes(c);
            assertTrue(reached.size() >= c.minimumReached(),
                    c.label() + ": only " + reached.size() + " route(s) were recovered from its sources, expected "
                            + "at least " + c.minimumReached() + ". The URL-construction style probably changed.");
        }
    }

    // ---- parsing ------------------------------------------------------------------------------------------------

    private static boolean excluded(Client c, String route) {
        return NOT_APPLICABLE.get(c.label()).containsKey(route) || KNOWN_GAPS.get(c.label()).containsKey(route);
    }

    /** The literal segments the server branches on. */
    private static Set<String> dispatchedRoutes() {
        String source = read(repoRoot().resolve(DISPATCH));
        Set<String> routes = new TreeSet<>();
        for (Pattern p : List.of(SWITCH_CASE, SEGMENT_TEST)) {
            Matcher m = p.matcher(source);
            while (m.find()) routes.add(m.group(1));
        }
        return routes;
    }

    /** The path segments a client's sources name, comments removed. */
    private static Set<String> reachedRoutes(Client c) {
        Set<String> reached = new LinkedHashSet<>();
        for (Path source : c.sources()) {
            String code = stripComments(read(repoRoot().resolve(source)));
            for (Pattern p : List.of(LITERAL_PATH, INTERPOLATED_PATH)) {
                Matcher m = p.matcher(code);
                while (m.find()) reached.add(m.group(1));
            }
        }
        return reached;
    }

    /**
     * Removes block and line comments. The line rule skips {@code //} preceded by a colon so a {@code https://}
     * URL does not truncate the rest of its line — which would under-count and raise a false alarm.
     */
    private static String stripComments(String source) {
        return source.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("(?<!:)//[^\\n]*", " ");
    }

    private static List<Path> sourcesUnder(Path dir, String extension) {
        try (Stream<Path> walk = Files.walk(repoRoot().resolve(dir))) {
            return walk.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(extension))
                    .map(p -> repoRoot().relativize(p))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot walk " + dir, e);
        }
    }

    private static Path repoRoot() {
        try {
            // …/repository-integration-tests/target/test-classes → the repo root is three parents up.
            Path testClasses = Path.of(
                    ClientRouteParityTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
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
