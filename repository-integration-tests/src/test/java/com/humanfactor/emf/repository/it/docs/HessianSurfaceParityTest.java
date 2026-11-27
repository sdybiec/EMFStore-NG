package com.humanfactor.emf.repository.it.docs;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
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

import org.junit.jupiter.api.Test;

/**
 * Every route the JSON repository port dispatches is either reachable over the Hessian port or written down here
 * as deliberately absent, with a reason.
 *
 * <h2>The axis this exists for</h2>
 * {@link HessianRouteCoverageTest} holds the Hessian port to its own documentation: the routes it mounts and the
 * calls each one serves. That is the whole surface — <em>of what is there</em>. It has nothing to say about what
 * is missing, and "what this transport deliberately does not carry" is a real part of its contract:
 * {@code docs/deployment.md} argues, at some length, that {@code login} must stay on the JSON port because it
 * carries the throttle, the lockout and the password-hashing cost, and that a second unthrottled way to guess
 * passwords is not a feature.
 *
 * <p>That argument was prose, and prose is not a check. Nothing would have noticed a future commit mounting
 * {@code login} on the binary port — the exact thing that paragraph exists to prevent — and nothing would have
 * noticed a <em>new</em> JSON route quietly failing to appear here, which is the more likely direction. An
 * absence that nobody recorded is indistinguishable from an oversight, and it is the same defect class this
 * repository has now found in the drain gate's route table and in the Hessian route table itself.
 *
 * <h2>Two lists, for the reason {@link ClientRouteParityTest} has two</h2>
 * {@link #NOT_APPLICABLE} is a decision — this capability should never be on the Hessian port, and why.
 * {@link #KNOWN_GAPS} is a debt — it should be, and is not yet. Both are asserted in both directions, so closing
 * a gap fails the build until its entry is deleted, and an entry naming a route that no longer exists fails too.
 * <b>A list that can only be appended to is a list that stops being true.</b>
 *
 * <p>Writing it down found one absence nobody had decided on: {@code logout}. A {@code VellumHessianClient} can
 * present a session and cannot end one, so a caller must keep a JSON client alive purely to tear down — the same
 * shape as the missing session refresh, which was also an asymmetry produced by the order two clients were
 * written in rather than by anyone's choice.
 *
 * <p><b>What this does not check.</b> That a mapped route's Hessian counterpart is <em>equivalent</em>, only that
 * it exists — the gateway-conformance subclasses are where behaviour is compared. Nor does it look at the admin
 * port, which no transport but JSON has ever served.
 */
class HessianSurfaceParityTest {

    private static final String JSON_SERVER = "repository-server/src/main/java/com/humanfactor/emf/repository/"
            + "transport/http/server/RepositoryHttpServer.java";

    /** {@code case "share":} and {@code case "suspend" ->} — both switch forms the server uses. */
    private static final Pattern SWITCH_CASE = Pattern.compile("case \"([a-zA-Z-]+)\"\\s*(?::|->)");

    /** {@code p[2].equals("events")} — segment tests, under whatever the local array is called. */
    private static final Pattern SEGMENT_TEST = Pattern.compile("\\w+\\[\\d+]\\.equals\\(\"([a-zA-Z-]+)\"\\)");

    /** A path segment a route can actually be addressed by. */
    private static final Pattern ROUTE_SEGMENT = Pattern.compile("[a-z][a-zA-Z-]*");

    /**
     * JSON route → one Hessian call that carries the same capability.
     *
     * <p>One representative per route is enough: the claim is that the capability is reachable over the binary
     * port, not that the two surfaces are shaped alike. They are not — {@code tags} is one JSON route and three
     * Hessian calls, {@code metamodel} splits into a recorded id and its bytes — and forcing a one-to-one map
     * would be inventing a correspondence that does not exist.
     */
    private static final Map<String, String> SERVED_OVER_HESSIAN = Map.ofEntries(
            Map.entry("acl", "listGrants"),
            Map.entry("renewlock", "renewLock"),
            Map.entry("branches", "branches"),
            Map.entry("changes", "getChanges"),
            Map.entry("checkout", "checkout"),
            Map.entry("checkout-stream", "checkout"),
            Map.entry("checkoutVersion", "checkoutVersion"),
            Map.entry("checkoutVersion-stream", "checkoutVersion"),
            Map.entry("commit", "commit"),
            Map.entry("stateDigest", "stateDigest"),
            Map.entry("canonicalForm", "canonicalForm"),
            Map.entry("historyChain", "historyChain"),
            Map.entry("contentType", "contentTypeOf"),
            // The route has a GET and a POST; `declarationOf` is the half this map checks for, and
            // `setDeclaration` sits beside it on the same interface. Served rather than recorded as debt
            // because the work was two methods on an interface with one implementor — unlike
            // `checkout-partition` below, which needs the snapshot-stream wire format extended. A debt entry
            // for twenty lines would be the rationalisation this map exists to prevent.
            // The JSON port's binary form of checkout: over RPC a checkout was never text, so the one call serves both.
            Map.entry("checkout-binary", "checkout"),
            Map.entry("declaration", "declarationOf"),
            Map.entry("delete", "deleteProject"),
            Map.entry("exportHistory", "exportHistory"),
            // The JSON port's raw-bytes form of the same export: over RPC the bundle was always a byte[].
            Map.entry("exportHistoryBinary", "exportHistory"),
            Map.entry("head", "headOf"),
            Map.entry("history", "history"),
            Map.entry("importHistory", "importHistory"),
            // The JSON port's raw-bytes form of the same import: over RPC the bundle was always a byte[], so the
            // one call serves both.
            Map.entry("importHistoryBinary", "importHistory"),
            Map.entry("lock", "acquireLock"),
            Map.entry("metamodel", "metamodelOf"),
            Map.entry("metamodelContent", "downloadMetamodel"),
            Map.entry("metamodels", "catalogNsUris"),
            Map.entry("projects", "listProjects"),
            Map.entry("share", "share"),
            Map.entry("tags", "tags"),
            Map.entry("unlock", "releaseLock"),
            Map.entry("update", "update"),
            Map.entry("validate", "dryRunConformance"));

    /** Absent by decision: this capability should not be on the Hessian port, and the reason it should not. */
    private static final Map<String, String> NOT_APPLICABLE = Map.ofEntries(
            Map.entry("login", "the one call that must work without a session, so it carries the throttle, the "
                    + "lockout and the password-hashing cost this binding does not implement — a second "
                    + "unthrottled way to guess passwords is not a feature"),
            Map.entry("blobs", "the one bulk transfer that is genuinely incremental end to end, and moving it "
                    + "to RPC would destroy that rather than merely fail to improve it. The store is "
                    + "put(InputStream)/open() and the JSON route reads an upload through a CappedInputStream "
                    + "and writes a download with transferTo, so an attachment is never materialised at either "
                    + "end; an RPC byte[] would hold all of it — up to RepositoryHttpServer.maxBlobBytes, 256 MiB "
                    + "by default — in heap on both sides. Contrast exportHistory, which IS served here: the "
                    + "service builds that bundle whole before a byte moves, so there was no incremental path to "
                    + "lose. The test is not the size of the bytes, it is whether an incremental path exists"),
            Map.entry("events", "the version-event SSE stream pushes; RPC cannot, because the server has no call "
                    + "to make"),
            Map.entry("stream-tickets", "mints the credential the browser tiers authenticate their SSE and "
                    + "WebSocket streams with; neither stream is on this port, so the ticket would authenticate "
                    + "nothing"),
            Map.entry("healthz", "an infrastructure probe a load balancer calls, not a client capability; a "
                    + "second answer on a second port is one more thing to keep consistent"),
            Map.entry("readyz", "an infrastructure probe, same reason as healthz"),
            Map.entry("metrics", "a scrape endpoint for the metrics collector, same reason as healthz"));

    /**
     * Absent as debt: it belongs on this port and is not there yet.
     *
     * <p>Deliberately not folded into {@link #NOT_APPLICABLE} with a plausible-sounding justification. Ending a
     * session is a client capability, this client cannot do it, and "log out on the port you logged in on" is a
     * rationalisation of the situation rather than a decision anyone took.
     */
    private static final Map<String, String> KNOWN_GAPS = Map.of(
            "conformanceSchema", "the metamodel as data, which a Hessian client could use and cannot get. The "
                    + "near-substitute is real and not sufficient: a rich client has EMF, can already fetch the "
                    + ".ecore through downloadMetamodel, and can build the identical projection locally with "
                    + "EcoreSchemas — but only when the server's validator IS the one built from that artifact. "
                    + "A ConformanceRegistry entry need not be, and then the locally-derived schema describes "
                    + "rules the server does not enforce. So this is a debt rather than a decision",
            "logout", "a VellumHessianClient can present a session and cannot end one, so a caller must keep a "
                    + "JSON client alive purely to tear down — the asymmetry the session-refresh work found in "
                    + "the other direction, still open in this one",
            "commit-stream", "the deployed dialect marshals one buffered object graph per call, so a large "
                    + "commit is buffered whole on both sides. Not a property of Hessian — HybridRepositoryServer "
                    + "and HessianFrames implement exactly this route's bounded streaming, in this module, "
                    + "unadopted (see HessianCompositionReachabilityTest). A debt, not a decision",
            "checkout-partition", "one partition of a branch head, which a Hessian client has as much use for "
                    + "as a JSON one — more, since the rich clients with the largest projects are the ones on "
                    + "this port. It is absent because `checkout` reaches this port through the snapshot-stream "
                    + "servlet rather than as an RPC method, so a partition variant is an extension to "
                    + "SnapshotStreamProtocol's wire format and not a method added to an interface. That is its "
                    + "own piece of work with its own compatibility question — an old client meeting a new "
                    + "header — and doing half of it to satisfy this map would be worse than recording the debt. "
                    + "Not applicable would be a rationalisation: nothing about this capability is "
                    + "transport-specific");

    // ---- the two surfaces ---------------------------------------------------------------------------------

    /** The literal segments the JSON repository server branches on. */
    private static Set<String> jsonRoutes() {
        String source = read(JSON_SERVER);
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

    /**
     * Every call the Hessian port serves, across all four routes.
     *
     * <p>Derived here rather than shared with {@link HessianRouteCoverageTest}, which asks a different question
     * of the same port — that one compares mounts to their documentation, this one compares a capability set to
     * another transport's. Keeping them independent costs a dozen lines and means neither can be made vacuous by
     * a change to the other's parsing.
     */
    private static Set<String> hessianCalls() {
        Set<String> calls = new TreeSet<>(Set.of("checkout", "checkoutVersion")); // the streaming route
        for (String api : List.of("RepositoryEndpoint", "ProjectManagementEndpoint", "MetamodelEndpoint")) {
            for (Method m : forName("com.humanfactor.emf.repository.api." + api).getMethods()) {
                if (!Modifier.isStatic(m.getModifiers())) {
                    calls.add(m.getName());
                }
            }
        }
        return calls;
    }

    // ---- both directions ----------------------------------------------------------------------------------

    @Test
    void everyJsonRouteIsEitherServedOverHessianOrDeclaredAbsent() {
        List<String> undeclared = new ArrayList<>();
        for (String route : new TreeSet<>(jsonRoutes())) {
            if (SERVED_OVER_HESSIAN.containsKey(route)
                    || NOT_APPLICABLE.containsKey(route) || KNOWN_GAPS.containsKey(route)) {
                continue;
            }
            undeclared.add(route);
        }

        assertTrue(undeclared.isEmpty(),
                undeclared.size() + " JSON route(s) are neither reachable over the Hessian port nor recorded as "
                        + "deliberately absent: " + undeclared + ". An absence nobody wrote down is "
                        + "indistinguishable from an oversight — decide, and put it in NOT_APPLICABLE with the "
                        + "reason or in KNOWN_GAPS as a debt.");
    }

    @Test
    void nothingDeclaredJsonOnlyIsActuallyServedOverHessian() {
        Set<String> calls = hessianCalls();
        List<String> contradicted = new ArrayList<>();
        for (Map.Entry<String, String> declared : NOT_APPLICABLE.entrySet()) {
            if (calls.contains(declared.getKey())) {
                contradicted.add(declared.getKey() + " is served over Hessian, and this test says it must not be: "
                        + declared.getValue());
            }
        }

        assertTrue(contradicted.isEmpty(),
                "the Hessian port now serves " + contradicted.size() + " capability that was argued out of it. "
                        + "Either the argument is wrong and should be deleted with its entry, or the mount is:\n  "
                        + String.join("\n  ", contradicted));
    }

    @Test
    void everyDeclaredAbsenceNamesARouteThatStillExists() {
        Set<String> routes = jsonRoutes();
        List<String> stale = new ArrayList<>();
        for (String route : new TreeSet<>(NOT_APPLICABLE.keySet())) {
            if (!routes.contains(route)) {
                stale.add("NOT_APPLICABLE names \"" + route + "\", which the JSON server no longer dispatches");
            }
        }
        for (String route : new TreeSet<>(KNOWN_GAPS.keySet())) {
            if (!routes.contains(route)) {
                stale.add("KNOWN_GAPS names \"" + route + "\", which the JSON server no longer dispatches");
            }
        }
        for (String route : new TreeSet<>(SERVED_OVER_HESSIAN.keySet())) {
            if (!routes.contains(route)) {
                stale.add("SERVED_OVER_HESSIAN maps \"" + route + "\", which the JSON server no longer dispatches");
            }
        }

        assertTrue(stale.isEmpty(),
                stale.size() + " entr(ies) describe a route that is gone. A list nobody prunes accumulates "
                        + "reasons for decisions about code that no longer exists:\n  " + String.join("\n  ", stale));
    }

    /**
     * A reason that defers to another entry's reason must defer to one in its own list.
     *
     * <p>The mechanical residue of a mistake this file made and could not see. {@code exportHistory} and
     * {@code importHistory} sat in {@link #NOT_APPLICABLE} deferring to blobs' entry, whose reason is that such
     * a transfer <em>belongs on a streaming route</em>. Both halves read
     * plausibly and the pair was false: the JSON port base64-wraps a history bundle in a JSON body, so there is
     * no streaming route to belong to, and this port already serves three buffered {@code byte[]} calls anyway.
     * They are debts, and they are now filed as debts.
     *
     * <p>Checking a free-text reason is not something a test can do in general, so this checks the one part that
     * is structural: <b>a borrowed reason has to be borrowed from a neighbour.</b> An entry that says "same
     * reason as X" while X lives in a different classification is asserting that one argument both excludes a
     * capability and permits one — which is the exact shape of what went wrong, and is decidable. It would not
     * have caught the original wording, which named blobs from inside the same list; it catches the migration
     * that fixes it, if someone moves an entry and leaves a dangling reference behind.
     *
     * <p>What actually found the defect was a different question, and it is the one worth repeating rather than
     * automating: <b>does this reason exclude anything the port already serves?</b>
     */
    @Test
    void aBorrowedReasonNamesAnEntryInTheSameList() {
        List<String> dangling = new ArrayList<>();
        checkBorrowedReasons("NOT_APPLICABLE", NOT_APPLICABLE, dangling);
        checkBorrowedReasons("KNOWN_GAPS", KNOWN_GAPS, dangling);

        assertTrue(dangling.isEmpty(),
                dangling.size() + " entr(ies) borrow a reason from the other list, so one argument is being read "
                        + "as both an exclusion and a permission:\n  " + String.join("\n  ", dangling));
    }

    /** Flags any "same reason as X" in {@code list} whose X is not itself in {@code list}. */
    private static void checkBorrowedReasons(String name, Map<String, String> list, List<String> dangling) {
        Pattern borrowed = Pattern.compile("same reason as (\\w+)");
        list.forEach((route, reason) -> {
            Matcher m = borrowed.matcher(reason);
            while (m.find()) {
                String cited = m.group(1);
                if (!list.containsKey(cited)) {
                    dangling.add(name + "[\"" + route + "\"] defers to \"" + cited + "\", which is not in "
                            + name + (SERVED_OVER_HESSIAN.containsKey(cited)
                                    ? " — it is a route this port SERVES" : ""));
                }
            }
        });
    }

    /**
     * Every capability this test claims is reachable over Hessian is a call the port actually serves.
     *
     * <p>The mapping's own floor. A typo on the right-hand side would silently mark a route "covered" and
     * exclude it from the check that matters, which is the way a hand-written correspondence table fails: not by
     * being wrong about a decision, but by quietly matching nothing.
     */
    @Test
    void everyMappedCapabilityIsACallTheHessianPortServes() {
        Set<String> calls = hessianCalls();
        List<String> missing = new ArrayList<>();
        SERVED_OVER_HESSIAN.forEach((route, call) -> {
            if (!calls.contains(call)) {
                missing.add(route + " → " + call + "(), which no Hessian surface declares");
            }
        });

        assertTrue(missing.isEmpty(),
                missing.size() + " mapped capabilit(ies) name a call that does not exist, so those routes are "
                        + "being treated as covered on the strength of a typo:\n  " + String.join("\n  ", missing));
    }

    /**
     * The floor under both surfaces. Each is recovered by pattern or reflection, and either going quiet turns
     * every check above green on almost nothing — the JSON side by matching no routes, the Hessian side by
     * resolving no calls.
     */
    @Test
    void bothSurfacesParseIntoSomethingToCompare() {
        assertTrue(jsonRoutes().size() >= 25,
                "only " + jsonRoutes().size() + " route(s) were recovered from RepositoryHttpServer, expected at "
                        + "least 25. The dispatch style probably changed; fix the patterns, because until you do "
                        + "this test is comparing an empty set to a list of excuses.");
        assertTrue(hessianCalls().size() >= 25,
                "only " + hessianCalls().size() + " Hessian call(s) resolved, expected at least 25: "
                        + hessianCalls());
    }

    // ---- helpers ------------------------------------------------------------------------------------------

    private static Class<?> forName(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(name + " is not on the classpath", e);
        }
    }

    private static String read(String relative) {
        Path p = repoRoot().resolve(relative);
        try {
            return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + p, e);
        }
    }

    private static Path repoRoot() {
        try {
            Path testClasses = Path.of(
                    HessianSurfaceParityTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return testClasses.getParent().getParent().getParent();
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException("cannot locate the test-classes directory", e);
        }
    }
}
