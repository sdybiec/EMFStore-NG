package com.humanfactor.emf.repository.it.docs;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * Every production class in {@code repository-transport-hessian} is either reachable from a composition root or
 * declared here as not deployed, with a reason.
 *
 * <h2>The question {@link ProductionControlReachabilityTest} could not ask</h2>
 * That test decides <b>non-isolation</b> — is this class named, as code, by any other production file? — and says
 * so plainly, along with the limit: "a class two other unreached classes talk to passes", and closing that needs
 * "a test per control entering through the composition root". This is that test, for one module.
 *
 * <p>The limit is not theoretical. {@code ReloadableSslContext} passed the non-isolation check for its whole life
 * — {@code JettyHttpServer} takes one as a parameter — while no production source anywhere ever constructed one,
 * so a launched node could not rotate a certificate on any port. <b>"Does anything mention this?" and "does a
 * composition root build one?" are different questions, and only the first had been asked.</b>
 *
 * <h2>What a root is here</h2>
 * The module is optional and is reached only through two SPIs, so the roots are read from
 * {@code META-INF/services} rather than named in this file — a new provider becomes a root without anyone
 * remembering to add it. To those is added the one client entry point a caller constructs directly
 * ({@link #CLIENT_ROOTS}), because a client facade is a composition root operated by somebody else's {@code main}
 * and would otherwise look identical to dead code.
 *
 * <p>Reachability is the transitive closure of "names, as code" from those roots, with comments, imports and
 * string literals stripped first. Those three exclusions are not mine; they were each forced by a false pass on
 * the earlier test, which documents them, and the only outside reference to any class below is exactly that kind
 * — {@code JettyConnectors}' javadoc mentioning {@code TransformedHessianServer}.
 *
 * <h2>What it found</h2>
 * Fourteen of the module's twenty-three classes are reachable. The other nine form three self-contained islands,
 * and none of them had ever been written down anywhere as undeployed — a reader comparing the module's file list
 * to what a node runs had no way to tell an alternative that lost from a wire somebody forgot. That
 * indistinguishability is the gap this closes; {@link #NOT_DEPLOYED} is the answer, and both directions are
 * asserted so it stays one.
 */
class HessianCompositionReachabilityTest {

    private static final String MODULE = "repository-transport-hessian";
    private static final String SOURCES = MODULE + "/src/main/java";
    private static final String SERVICES = MODULE + "/src/main/resources/META-INF/services";

    /** {@code /* … *​/} and {@code // …} — a javadoc {@code @link} is a description, not a wire. */
    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
    private static final Pattern LINE_COMMENT = Pattern.compile("//[^\\n]*");
    private static final Pattern STRING_LITERAL = Pattern.compile("\"(\\\\.|[^\"\\\\])*\"");
    private static final Pattern IMPORT = Pattern.compile("(?m)^\\s*import .*$");

    /**
     * A composition root somebody else's {@code main} builds: the documented way to reach this port from a client.
     *
     * <p>{@code docs/deployment.md} sends every caller here, and {@code HessianRouteCoverageTest} holds it to
     * serving all four routes. It is constructed by no production code in this repository and never will be,
     * which is what a client entry point looks like.
     */
    private static final Map<String, String> CLIENT_ROOTS = Map.of(
            "VellumHessianClient", "the documented client facade over all four routes — a caller constructs it");

    /**
     * Built, kept, and run by nothing a deployment starts. Each entry is a decision, and the reason is the
     * decision rather than a restatement of the fact.
     *
     * <p>Three islands, not nine unrelated classes, which is why they are grouped by the dialect they belong to.
     * <b>The point of writing them down is that an undeployed alternative and an unwired control look identical
     * from outside</b> — and this repository has now shipped both.
     */
    private static final Map<String, String> NOT_DEPLOYED = Map.ofEntries(
            // Island 1: the neutral-map dialect. Encodes each call as a WireCodec neutral map inside a Hessian-2
            // body — the same representation the JSON transport uses, in binary. The interface-proxy dialect
            // (HessianRpcClient ↔ VellumHessianServlet) was taken instead, and is what the SPI boots.
            Map.entry("RemoteRepositoryService", "neutral-map dialect (client); the interface-proxy dialect was "
                    + "adopted instead and is what the SPI boots"),
            Map.entry("HessianRepositoryServer", "neutral-map dialect (server), paired with "
                    + "RemoteRepositoryService; not adopted"),

            // Island 2: the hybrid dialect. RPC for the chatty calls, length-framed streaming above a size
            // threshold so a large change package moves one bounded frame at a time. This is a CAPABILITY the
            // deployed port does not have, not merely a different encoding of the same one: VellumHessianServlet
            // marshals one buffered object graph per call.
            Map.entry("HybridRepositoryClient", "hybrid dialect (client): RPC below a size threshold, framed "
                    + "streaming above it; not adopted, so the deployed port buffers each call whole"),
            Map.entry("HybridRepositoryServer", "hybrid dialect (server), paired with HybridRepositoryClient; "
                    + "not adopted"),
            Map.entry("HessianFrames", "the length-framed streaming envelope the hybrid dialect is built on; "
                    + "reachable only from it"),

            // Shared support for islands 1 and 2 — and worth its own note, because a reader looking for how the
            // DEPLOYED port guards deserialization will find the wrong file. It inlines its own allowlist in
            // HessianDomainSerializerFactory and does not touch this class.
            Map.entry("HessianWire", "the neutral-map envelope both undeployed dialects share"),
            Map.entry("HessianTypeAllowlist", "the deserialization guard of the two undeployed dialects. The "
                    + "deployed port does not use it — HessianDomainSerializerFactory declares its own allowlist "
                    + "inline — so this is not the file that guards a running node"),

            // Island 3: alternative hosts for the adopted dialect. Both serve the same interface; the SPI boots
            // JettyHessianServer.
            Map.entry("HessianRpcServer", "the JDK com.sun.net.httpserver host for the adopted dialect, for an "
                    + "embedding that ships no Jetty; the SPI boots JettyHessianServer"),
            Map.entry("TransformedHessianServer", "the alternative Jetty deployment mounting Caucho's own "
                    + "servlet through an Eclipse-Transformer-ported jar; benchmarked against the skeleton host "
                    + "in DeploymentBenchmarkTest, which is the evidence for booting the other one"));

    // ---- the module, and what a deployment reaches --------------------------------------------------------

    /** Simple name → source path, for every production class in the module. */
    private static Map<String, Path> moduleClasses() {
        Map<String, Path> classes = new HashMap<>();
        try (Stream<Path> paths = Files.walk(repoRoot().resolve(SOURCES))) {
            paths.filter(p -> p.getFileName().toString().endsWith(".java"))
                    .filter(p -> !p.getFileName().toString().equals("package-info.java"))
                    .forEach(p -> {
                        String name = p.getFileName().toString();
                        classes.put(name.substring(0, name.length() - ".java".length()), p);
                    });
        } catch (IOException e) {
            throw new UncheckedIOException("cannot walk " + SOURCES, e);
        }
        return classes;
    }

    /** The SPI implementations a {@code ServiceLoader} instantiates — the roots a launched node enters by. */
    private static Set<String> spiRoots() {
        Set<String> roots = new LinkedHashSet<>();
        try (Stream<Path> files = Files.list(repoRoot().resolve(SERVICES))) {
            // Regular files only: a services directory that turned out to hold subdirectories used to make this
            // die with "Is a directory" instead of reporting an empty root set, which is the finding.
            files.filter(Files::isRegularFile).forEach(f -> {
                for (String line : read(f).split("\\R")) {
                    String name = line.trim();
                    if (!name.isEmpty() && !name.startsWith("#")) {
                        roots.add(name.substring(name.lastIndexOf('.') + 1));
                    }
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException("cannot list " + SERVICES, e);
        }
        return roots;
    }

    /** The transitive closure of "names, as code" from the roots. */
    private static Set<String> reachable() {
        Map<String, Path> classes = moduleClasses();
        Map<String, String> code = new HashMap<>();
        classes.forEach((name, path) -> code.put(name, stripped(read(path))));

        Set<String> seen = new LinkedHashSet<>();
        Deque<String> pending = new ArrayDeque<>(spiRoots());
        pending.addAll(CLIENT_ROOTS.keySet());
        while (!pending.isEmpty()) {
            String name = pending.pop();
            if (!seen.add(name) || !code.containsKey(name)) {
                continue;
            }
            String body = code.get(name);
            for (String other : classes.keySet()) {
                if (!other.equals(name) && !seen.contains(other)
                        && Pattern.compile("\\b" + Pattern.quote(other) + "\\b").matcher(body).find()) {
                    pending.push(other);
                }
            }
        }
        return seen;
    }

    private static String stripped(String source) {
        String s = BLOCK_COMMENT.matcher(source).replaceAll(" ");
        s = LINE_COMMENT.matcher(s).replaceAll(" ");
        s = STRING_LITERAL.matcher(s).replaceAll("\"\"");
        return IMPORT.matcher(s).replaceAll(" ");
    }

    // ---- both directions ----------------------------------------------------------------------------------

    @Test
    void everyClassIsReachableFromACompositionRootOrDeclaredUndeployed() {
        Set<String> reached = reachable();
        List<String> undeclared = new ArrayList<>();
        for (String name : new TreeSet<>(moduleClasses().keySet())) {
            if (reached.contains(name) || NOT_DEPLOYED.containsKey(name)) {
                continue;
            }
            undeclared.add(name);
        }

        assertTrue(undeclared.isEmpty(),
                undeclared.size() + " class(es) in " + MODULE + " are built by no composition root and are not "
                        + "declared undeployed: " + undeclared + ". An alternative that was not adopted and a "
                        + "control nobody wired look identical from here — say which this is, in NOT_DEPLOYED, "
                        + "with the reason.");
    }

    @Test
    void nothingDeclaredUndeployedIsActuallyReached() {
        Set<String> reached = reachable();
        List<String> contradicted = new ArrayList<>();
        for (Map.Entry<String, String> declared : NOT_DEPLOYED.entrySet()) {
            if (reached.contains(declared.getKey())) {
                contradicted.add(declared.getKey() + ", declared undeployed because: " + declared.getValue());
            }
        }

        assertTrue(contradicted.isEmpty(),
                contradicted.size() + " class(es) are now reachable from a composition root while still being "
                        + "declared undeployed. Adopting one of these is a real change — delete its entry and say "
                        + "so, rather than leaving a note claiming a deployment does not run it:\n  "
                        + String.join("\n  ", contradicted));
    }

    @Test
    void everyDeclarationNamesAClassThatStillExists() {
        Set<String> classes = moduleClasses().keySet();
        List<String> stale = new ArrayList<>();
        for (String name : new TreeSet<>(NOT_DEPLOYED.keySet())) {
            if (!classes.contains(name)) {
                stale.add("NOT_DEPLOYED names " + name + ", which the module no longer contains");
            }
        }
        for (String name : new TreeSet<>(CLIENT_ROOTS.keySet())) {
            if (!classes.contains(name)) {
                stale.add("CLIENT_ROOTS names " + name + ", which the module no longer contains");
            }
        }

        assertTrue(stale.isEmpty(),
                stale.size() + " declaration(s) describe a class that is gone:\n  " + String.join("\n  ", stale));
    }

    /**
     * The floor. Reachability is a closure over pattern matches, and a change to the module's layout or to the
     * services files could shrink the root set to nothing — at which point every class looks undeployed, the
     * first check fails loudly, and the second passes vacuously. This makes the first failure legible.
     */
    @Test
    void theRootsAndTheModuleBothResolve() {
        assertTrue(spiRoots().size() >= 2,
                "only " + spiRoots() + " resolved from " + SERVICES + "; this module is reached through its SPIs "
                        + "and nothing else, so an empty root set makes every class below look undeployed");
        assertTrue(moduleClasses().size() >= 20,
                "only " + moduleClasses().size() + " production class(es) were found under " + SOURCES);
        assertTrue(reachable().size() >= 12,
                "only " + reachable().size() + " class(es) are reachable from the roots, which is fewer than the "
                        + "adopted dialect needs to serve a request: " + new TreeSet<>(reachable()));
    }

    // ---- helpers ------------------------------------------------------------------------------------------

    private static String read(Path p) {
        try {
            return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + p, e);
        }
    }

    private static Path repoRoot() {
        try {
            Path testClasses = Path.of(HessianCompositionReachabilityTest.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            return testClasses.getParent().getParent().getParent();
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException("cannot locate the test-classes directory", e);
        }
    }
}
