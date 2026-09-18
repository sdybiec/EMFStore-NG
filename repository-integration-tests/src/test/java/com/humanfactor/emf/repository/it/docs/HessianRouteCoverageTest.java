package com.humanfactor.emf.repository.it.docs;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The Hessian port's route table in {@code docs/deployment.md} must name every route it mounts and every call
 * each route serves — and nothing else.
 *
 * <h2>Why this port needed its own coverage check</h2>
 * {@link OpenApiCoverageTest} holds the two JSON ports to their OpenAPI documents in both directions, and it
 * found both incomplete. Nothing held the Hessian port to anything. Its only external description is a Markdown
 * table, hand-written, three columns wide, and an incomplete table reads exactly like a complete one — the
 * finding that produced the OpenAPI check in the first place, restated for the transport that had no check.
 *
 * <p>And the unit of coverage is different here, which is the reason this is a separate test rather than a third
 * {@code Contract} row. On the JSON ports a path <em>is</em> an operation, so comparing path sets compares the
 * whole surface. Over RPC a path is only a <b>mount</b>: one skeleton dispatches exactly one interface, so
 * {@code /rpc/projects} is thirteen operations behind one segment. A path-level check would have called this port
 * fully documented while any number of its calls went unmentioned — so this compares <em>methods</em> to the row
 * that describes them, which is the granularity at which this transport's surface can actually drift.
 *
 * <p>It drifted immediately. Three rows described their calls in prose where the rest name them — "head,
 * changes, the {@code sync} lock" for {@code headOf}/{@code getChanges}/{@code acquireLock}/
 * {@code releaseLock}, "upload/downloadMetamodel" eliding {@code uploadMetamodel}, and "whole-project snapshot
 * (NDJSON)" for {@code checkout}/{@code checkoutVersion} — so seven of the port's twenty-eight calls were not
 * named anywhere a reader could search for them. Nothing was wrong in the table, and that is the point: prose
 * that summarises a surface cannot be checked against it, and stops matching silently.
 *
 * <p><b>What this does not check.</b> Names, not signatures: it catches a call that exists and is undocumented,
 * or is documented and does not exist, not one whose parameters changed. The mount set is recovered from
 * {@code JettyHessianServer} by pattern, so a host that starts mounting some other way would silently shrink it
 * — {@link #theMountsAndTheTableBothParseIntoRoutes()} is the floor that makes that loud rather than vacuous.
 */
@Tag("docs")
class HessianRouteCoverageTest {

    private static final String HOST = "repository-transport-hessian/src/main/java/com/humanfactor/emf/"
            + "repository/transport/hessian/server/JettyHessianServer.java";
    private static final String FACADE = "repository-transport-hessian/src/main/java/com/humanfactor/emf/"
            + "repository/transport/hessian/client/VellumHessianClient.java";
    private static final String SPI_PROVIDER = "repository-transport-hessian/src/main/java/com/humanfactor/emf/"
            + "repository/transport/hessian/server/HessianEmbeddedServerProvider.java";
    private static final Path DOC = Path.of("docs/deployment.md");

    /** The interfaces the routes dispatch all live in one API package. */
    private static final String API = "com.humanfactor.emf.repository.api.";

    /** {@code new VellumHessianServlet(endpoints, policy, MetamodelEndpoint.class), RPC_METAMODELS_PATH)}. */
    private static final Pattern RPC_MOUNT = Pattern.compile(
            "new VellumHessianServlet\\(endpoints, policy, (\\w+)\\.class\\),\\s*(\\w+)\\)");

    /** {@code new SnapshotStreamServlet(endpoints, policy), CHECKOUT_PATH)} — no interface, a byte stream. */
    private static final Pattern STREAM_MOUNT = Pattern.compile(
            "new SnapshotStreamServlet\\(endpoints, policy\\),\\s*(\\w+)\\)");

    /** {@code new HessianStreamServlet(endpoints, policy, HessianStreamServlet.Route.COMMIT), COMMIT_STREAM_PATH)}. */
    private static final Pattern FRAMED_MOUNT = Pattern.compile(
            "new HessianStreamServlet\\(endpoints, policy, [\\w.]+\\),\\s*(\\w+)\\)");

    /**
     * A row of the route table: {@code | `/rpc` | `RepositoryEndpoint` | commit, headOf, … |}.
     *
     * <p>The path class admits {@code -}, which it did not until {@code /commit-stream} and {@code /changes-stream}
     * were mounted. Worth a note because of how it failed: an unmatched row is not a parse error, it is a row that
     * does not exist, so the table read as though it were missing two entries it plainly contained and the failure
     * named the mounts rather than the pattern.
     */
    private static final Pattern TABLE_ROW = Pattern.compile("^\\| `(/[\\w/-]*)` \\| (.+?) \\| (.+?) \\|\\s*$",
            Pattern.MULTILINE);

    /** An identifier as it appears in a table cell, so {@code tags/tag/removeTag} yields all three. */
    private static final Pattern WORD = Pattern.compile("[a-zA-Z][a-zA-Z0-9]*");

    /**
     * The streaming route's calls, which no interface declares: {@code SnapshotStreamClient} is the contract and
     * it is a class, because the route returns a stream rather than a return value. {@code useSession} is
     * excluded by name — it binds the credential every route needs and is not one of this route's operations.
     */
    private static final String STREAM_CLIENT =
            "com.humanfactor.emf.repository.transport.hessian.client.SnapshotStreamClient";
    private static final Set<String> NOT_A_CALL = Set.of("useSession");

    /**
     * The framed streaming routes serve one {@code RepositoryEndpoint} call each, named here rather than derived.
     *
     * <p>Derivation is what the RPC rows get and it is not available for these: a framed route is one method
     * reached through a codec, not an interface a skeleton dispatches, so there is no type whose methods are the
     * route's calls. Mapping them to {@code RepositoryEndpoint} would be worse than naming them — the call-level
     * check would then demand each row name all five of its methods, and a {@code /commit-stream} row promising
     * {@code acquireLock} is exactly the kind of false table this test exists to prevent. {@code /checkout} is
     * named the same way, through {@link #STREAM_CLIENT}, for the same reason.
     */
    private static final Map<String, Set<String>> FRAMED_ROUTE_CALLS = Map.of(
            "/commit-stream", Set.of("commit"),
            "/changes-stream", Set.of("getChanges"));

    // ---- the port's mounts, and the table that describes them ---------------------------------------------

    /** Mounted path → the interface it dispatches, or null for the streaming route. */
    private static Map<String, Class<?>> mounts() {
        String source = read(HOST);
        Map<String, String> constants = pathConstants();
        Map<String, Class<?>> mounted = new LinkedHashMap<>();

        Matcher rpc = RPC_MOUNT.matcher(source);
        while (rpc.find()) {
            String path = constants.get(rpc.group(2));
            if (path != null) {
                mounted.put(path, api(rpc.group(1)));
            }
        }
        Matcher stream = STREAM_MOUNT.matcher(source);
        while (stream.find()) {
            String path = constants.get(stream.group(1));
            if (path != null) {
                mounted.put(path, null);
            }
        }
        Matcher framed = FRAMED_MOUNT.matcher(source);
        while (framed.find()) {
            String path = constants.get(framed.group(1));
            if (path != null) {
                mounted.put(path, null);
            }
        }
        return mounted;
    }

    /** Documented path → the calls its row names. */
    private static Map<String, Set<String>> documented() {
        Map<String, Set<String>> rows = new LinkedHashMap<>();
        Matcher m = TABLE_ROW.matcher(read(DOC.toString()));
        while (m.find()) {
            rows.put(m.group(1), words(m.group(3)));
        }
        return rows;
    }

    /** Documented path → the surface cell verbatim. */
    private static Map<String, String> surfaces() {
        Map<String, String> rows = new LinkedHashMap<>();
        Matcher m = TABLE_ROW.matcher(read(DOC.toString()));
        while (m.find()) {
            rows.put(m.group(1), m.group(2));
        }
        return rows;
    }

    // ---- both directions, at path level -------------------------------------------------------------------

    @Test
    void everyMountedRouteIsInTheDocumentedTable() {
        Set<String> undocumented = new TreeSet<>(mounts().keySet());
        undocumented.removeAll(documented().keySet());

        assertTrue(undocumented.isEmpty(),
                "the port mounts " + undocumented + " and the route table never mentions it. That table is the "
                        + "whole external description of this transport — a caller cannot discover a route by "
                        + "reading an interface they have not been told to look at.");
    }

    @Test
    void everyDocumentedRouteIsActuallyMounted() {
        Set<String> phantom = new TreeSet<>(documented().keySet());
        phantom.removeAll(mounts().keySet());

        assertTrue(phantom.isEmpty(),
                "the route table promises " + phantom + ", which nothing mounts — the worse direction, because a "
                        + "client written against it gets a 404 from a route the documentation says exists.");
    }

    // ---- both directions, at call level: the granularity this transport actually drifts at ----------------

    @Test
    void everyCallOnEveryServedInterfaceIsNamedInItsRow() {
        List<String> missing = new ArrayList<>();
        Map<String, Set<String>> rows = documented();
        mounts().forEach((path, api) -> {
            Set<String> named = rows.getOrDefault(path, Set.of());
            for (String call : calls(path, api)) {
                if (!named.contains(call)) {
                    missing.add(path + ": serves " + call + "(), the table's row does not name it");
                }
            }
        });

        assertTrue(missing.isEmpty(),
                missing.size() + " call(s) this port serves are named nowhere in its route table. A path is only "
                        + "a mount here — one skeleton, one interface — so the operations are the methods, and a "
                        + "row that summarises them in prose cannot be checked against them:\n  "
                        + String.join("\n  ", missing));
    }

    @Test
    void everyCallNamedInTheTableIsARealMethod() {
        List<String> phantom = new ArrayList<>();
        Map<String, Class<?>> mounted = mounts();
        documented().forEach((path, named) -> {
            if (!mounted.containsKey(path)) {
                return; // a phantom route, which everyDocumentedRouteIsActuallyMounted reports on its own terms
            }
            Set<String> real = calls(path, mounted.get(path));
            for (String call : named) {
                if (!real.contains(call)) {
                    phantom.add(path + ": the table names " + call + ", the surface has no such method");
                }
            }
        });

        assertTrue(phantom.isEmpty(),
                "the route table names " + phantom.size() + " call(s) that do not exist. Keep the cells to method "
                        + "names only — a cell that mixes names with prose cannot be checked in this direction, "
                        + "which is how the names in it stop being true:\n  " + String.join("\n  ", phantom));
    }

    /**
     * Each row names the interface its route dispatches.
     *
     * <p>The cheapest of these checks and the one with the widest reach, because the interface is what a caller
     * writes their code against: a row still saying {@code RepositoryEndpoint} after the mount moved to some
     * other contract sends every reader to the wrong type, and the call-level checks above would not notice —
     * they compare the row's calls to whatever the mount actually serves, so both sides move together. Only the
     * streaming route has no interface to name, and it is skipped rather than given a magic word to match.
     */
    @Test
    void everyRowNamesTheInterfaceItsRouteDispatches() {
        List<String> wrong = new ArrayList<>();
        Map<String, String> rows = surfaces();
        mounts().forEach((path, api) -> {
            if (api == null || !rows.containsKey(path)) {
                return;
            }
            if (!rows.get(path).contains(api.getSimpleName())) {
                wrong.add(path + ": dispatches " + api.getSimpleName() + ", the table's surface column says \""
                        + rows.get(path) + "\"");
            }
        });

        assertTrue(wrong.isEmpty(),
                wrong.size() + " row(s) name the wrong surface. A caller writes their code against the interface "
                        + "this column names, so a stale one is a compile error they hit before they reach the "
                        + "port:\n  " + String.join("\n  ", wrong));
    }

    // ---- and the client the table tells people to use ----------------------------------------------------

    /**
     * Every mounted route is reachable through {@code VellumHessianClient}.
     *
     * <p>{@link ClientRouteParityTest}'s axis, for this port: a route can be mounted, documented, and reachable
     * by nothing anyone ships. Per-<em>client</em> parity would be the wrong rule here — {@code HessianRpcClient}
     * and {@code SnapshotStreamClient} are deliberately single-route stubs — so the check is against the facade
     * the documentation actually points callers at, which is the one client that must reach all of them.
     *
     * <p>"The facade" is the facade plus the route clients it constructs, which is a widening this test needed
     * once the sync route stopped being one client. {@code VellumHessianClient} now composes a
     * {@code HybridRepositoryClient}, and the two framed streaming paths are named in that class rather than in
     * the facade — so a source-text check on the facade alone would have called two mounted, documented,
     * reachable routes unreachable. What is being asserted is that a caller holding the facade can get to the
     * route, not that the facade's own file spells the constant.
     */
    @Test
    void everyMountedRouteIsReachableThroughTheFacade() {
        String facade = facadeClosure();
        List<String> unreached = new ArrayList<>();
        for (Map.Entry<String, String> constant : pathConstants().entrySet()) {
            if (!mounts().containsKey(constant.getValue())) {
                continue;
            }
            if (!facade.contains("HessianPaths." + constant.getKey())) {
                unreached.add(constant.getValue() + " (HessianPaths." + constant.getKey() + ")");
            }
        }

        assertTrue(unreached.isEmpty(),
                "VellumHessianClient names no path for " + unreached + ". The route table sends callers to this "
                        + "one client for every route, so a route it does not resolve is a route that is served, "
                        + "documented, and reachable only by assembling a stub by hand.");
    }

    /**
     * The floor. Both sides of this comparison are recovered by pattern — the mounts from Java source, the rows
     * from Markdown — so either pattern falling out of date turns all four checks above green on almost nothing.
     */
    @Test
    void theMountsAndTheTableBothParseIntoRoutes() {
        Map<String, Class<?>> mounted = mounts();
        assertTrue(mounted.size() >= 6,
                "only " + mounted.size() + " mount(s) were recovered from JettyHessianServer, expected at least 6 "
                        + "(three RPC routes, the checkout stream and the two framed streams). The mount style "
                        + "probably changed; fix the patterns in this test, because until you do the coverage "
                        + "checks are comparing empty sets.");
        assertTrue(mounted.values().stream().filter(java.util.Objects::nonNull).count() >= 3,
                "no interface was resolved for the RPC mounts, so the call-level checks have nothing to compare: "
                        + mounted);
        assertTrue(documented().size() >= 4,
                "only " + documented().size() + " row(s) parsed out of the route table in " + DOC);
        assertTrue(calls("/checkout", null).containsAll(Set.of("checkout", "checkoutVersion")),
                "the streaming route's calls no longer resolve from SnapshotStreamClient: "
                        + calls("/checkout", null));
        assertTrue(mounted.keySet().containsAll(FRAMED_ROUTE_CALLS.keySet()),
                "the framed streaming routes " + FRAMED_ROUTE_CALLS.keySet() + " are not among the mounts "
                        + mounted.keySet() + "; the FRAMED_MOUNT pattern has probably stopped matching, which "
                        + "would leave those two routes silently exempt from every check above");
    }

    /**
     * The host this test parses is the host a launched node boots.
     *
     * <p>Everything above reads {@code JettyHessianServer}'s mounts, and a node reaches that class only through
     * the {@code EmbeddedServerProvider} SPI — so the link is an inference, and the inference is the kind that
     * rots quietly. A provider switched to some other host would leave all six checks passing about a route table
     * nothing serves, which is a more expensive way to be wrong than having no check at all. There is one
     * provider and it is small; naming it here costs a string comparison.
     */
    @Test
    void theHostThisTestReadsIsTheOneTheSpiBoots() {
        assertTrue(read(SPI_PROVIDER).contains("new JettyHessianServer("),
                "HessianEmbeddedServerProvider no longer constructs JettyHessianServer, so the mounts this test "
                        + "reads are not the mounts a launched node serves. Point HOST at the host the SPI boots.");
    }

    // ---- helpers ------------------------------------------------------------------------------------------

    /**
     * The facade's source, plus that of every client class it constructs — one hop, which is the depth the
     * facade actually delegates at.
     */
    private static String facadeClosure() {
        StringBuilder closure = new StringBuilder(read(FACADE));
        Matcher delegates = Pattern.compile("new (\\w*Client)\\(").matcher(closure.toString());
        Set<String> seen = new LinkedHashSet<>();
        while (delegates.find()) {
            seen.add(delegates.group(1));
        }
        for (String delegate : seen) {
            Path source = Path.of(FACADE).getParent().resolve(delegate + ".java");
            if (Files.exists(repoRoot().resolve(source))) {
                closure.append('\n').append(read(source.toString()));
            }
        }
        return closure.toString();
    }

    /** The public path constants the host mounts at, by field name. */
    private static Map<String, String> pathConstants() {
        Map<String, String> constants = new LinkedHashMap<>();
        try {
            Class<?> paths = Class.forName("com.humanfactor.emf.repository.transport.hessian.HessianPaths");
            for (Field f : paths.getFields()) {
                if (Modifier.isStatic(f.getModifiers()) && f.getType() == String.class) {
                    constants.put(f.getName(), (String) f.get(null));
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot read the Hessian path constants", e);
        }
        return constants;
    }

    /** The call names a route serves: an interface's methods, or the stream client's for the streaming route. */
    private static Set<String> calls(String path, Class<?> api) {
        Set<String> names = new TreeSet<>();
        if (api != null) {
            for (Method m : api.getMethods()) {
                names.add(m.getName());
            }
            return names;
        }
        Set<String> framed = FRAMED_ROUTE_CALLS.get(path);
        if (framed != null) {
            return new TreeSet<>(framed);
        }
        for (Method m : forName(STREAM_CLIENT).getDeclaredMethods()) {
            if (Modifier.isPublic(m.getModifiers()) && !NOT_A_CALL.contains(m.getName())) {
                names.add(m.getName());
            }
        }
        return names;
    }

    private static Set<String> words(String cell) {
        Set<String> words = new LinkedHashSet<>();
        Matcher m = WORD.matcher(cell);
        while (m.find()) {
            words.add(m.group());
        }
        return words;
    }

    private static Class<?> api(String simpleName) {
        return forName(API + simpleName);
    }

    private static Class<?> forName(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("the Hessian port mounts " + name + ", which is not on the classpath", e);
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
                    HessianRouteCoverageTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return testClasses.getParent().getParent().getParent();
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException("cannot locate the test-classes directory", e);
        }
    }
}
