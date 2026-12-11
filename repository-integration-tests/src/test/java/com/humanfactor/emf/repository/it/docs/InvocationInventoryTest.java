package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every way of running a check is itself reachable, and every opt-in gate is declared with a count that
 * reconciles.
 *
 * <p><b>Why.</b> A gate is unreachable if the command, profile, environment variable or workflow that runs it does
 * not run it — and that failure is silent in exactly the way a missing call site is. Two instances are on record:
 * four browser runners belonged to no workflow, and the {@code postgres-dialect} job provisioned a real PostgreSQL,
 * set {@code POSTGRES_URL}, and died on the first module with no matching test because it passed a property
 * Surefire ignores. In both, the entry point's *existence* read as coverage. See
 * {@code docs/design/testing-the-apparatus.md} §2.4.
 *
 * <p><b>The rule is split in two because the population is.</b> Some entry points must be *invoked* by CI; others
 * are deliberately opt-in because they cost minutes, and for those the requirement is that they are *findable* —
 * a gate nobody opens is also a gate nobody notices is shut. Conflating the two is what made the first version of
 * this measurement useless.
 *
 * <p><b>The fire rate was measured before the rule was trusted</b>, and the first measurement said 41 of 75 entry
 * points (55%) were unreferenced. That is not a finding, it is a category error, and it was two instrument bugs:
 *
 * <ul>
 *   <li>Browser runners scored 15/15 unreferenced because workflows name the <em>npm script</em>, not the
 *       {@code .mjs} file. Resolving the workflow → script → file edge transitively took that block to 0/15.</li>
 *   <li>Gated test classes scored 18/19 because benchmarks and torture tiers are cost-gated <em>by design</em>.
 *       Asking "does a workflow name it" was the wrong question for them; asking "is it declared" is right.</li>
 * </ul>
 *
 * <p>A third correction was to the unit, not the scan: the verification map's column counts <em>tests</em>, and
 * comparing it against a count of <em>classes</em> made two of three gates look wrong. The map was right both
 * times. Instruments here have now been wrong before their subject three times running, which is the reason
 * {@link #theTransitiveEdgeActuallyResolvesSomething()} exists.
 */
@Tag("docs")
class InvocationInventoryTest {

    private static final Path REPO = Path.of("..").toAbsolutePath().normalize();
    private static final Set<String> SKIP_DIRS = Set.of("node_modules", "target", ".git", "dist", "installers");

    /** An npm script that is a check: the default {@code test}, its {@code test:*} variants, and {@code verify}. */
    private static boolean isGateScript(String name) {
        return name.equals("test") || name.startsWith("test:") || name.equals("verify");
    }

    /**
     * Entry points that no workflow should be expected to invoke, each with the reason it is exempt. The first two
     * are about the script's nature, not its importance — neither can be a CI step at all. The third is a whole that
     * CI runs as its parts.
     */
    private static boolean exempt(String pkg, String name) {
        // A watch loop never terminates, so it cannot be a step; it is a developer convenience.
        if (name.endsWith(":watch")) {
            return true;
        }
        // Template sources are scaffolded into a throwaway project by vellum-create-app's `verify`, which runs
        // `vitest run` inside the *generated* app. The in-place package is never executed, by design.
        if (pkg.startsWith("vellum-create-app/templates/")) {
            return true;
        }
        // vellum-client-web's `test` is the whole suite, for a developer. CI runs it as its two halves: web-ci runs
        // `test:no-artifacts` and browser-e2e runs `test:artifacts`, the files that need the built server dist,
        // engine bundle and a JDK. Both halves are checked here like any other script, and freshness.test.ts checks
        // that together they are the whole suite and that each runs where its prerequisites are.
        return pkg.equals("vellum-client-web") && name.equals("test");
    }

    private record Script(String pkg, String name, String body) {
        String id() {
            return pkg + ":" + name;
        }
    }

    private static String read(Path p) {
        try {
            return Files.readString(p, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<Path> walk(String suffix) throws IOException {
        try (Stream<Path> tree = Files.walk(REPO)) {
            return tree.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(suffix))
                    .filter(p -> {
                        for (Path part : REPO.relativize(p)) {
                            if (SKIP_DIRS.contains(part.toString())) {
                                return false;
                            }
                        }
                        return true;
                    })
                    .toList();
        }
    }

    /** Every npm script in the tree, keyed by {@code pkgDir:name}. Parsed with a regex, not a JSON library. */
    private static Map<String, Script> npmScripts() throws IOException {
        Map<String, Script> all = new LinkedHashMap<>();
        for (Path pkgJson : walk("package.json")) {
            String pkg = REPO.relativize(pkgJson.getParent()).toString().replace('\\', '/');
            String text = read(pkgJson);
            Matcher block = Pattern.compile("\"scripts\"\\s*:\\s*\\{(.*?)\\n\\s*\\}", Pattern.DOTALL).matcher(text);
            if (!block.find()) {
                continue;
            }
            Matcher entry = Pattern.compile("\"([\\w:.-]+)\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(block.group(1));
            while (entry.find()) {
                Script s = new Script(pkg, entry.group(1), entry.group(2));
                all.put(s.id(), s);
            }
        }
        return all;
    }

    /**
     * Scripts a workflow runs, plus everything they reach. A workflow names {@code npm --prefix <pkg> run <name>}
     * (or {@code npm --prefix <pkg> test}); a reached script's body may in turn run a sibling script.
     */
    private static Set<String> reachable(Map<String, Script> scripts, String workflows) {
        Set<String> reached = new LinkedHashSet<>();
        for (Script s : scripts.values()) {
            String direct = "--prefix\\s+" + Pattern.quote(s.pkg()) + "\\s+(?:run\\s+)?" + Pattern.quote(s.name())
                    + "(?![\\w:.-])";
            if (Pattern.compile(direct).matcher(workflows).find()) {
                reached.add(s.id());
            }
        }
        boolean grew = true;
        while (grew) {
            grew = false;
            for (String id : List.copyOf(reached)) {
                Script s = scripts.get(id);
                Matcher m = Pattern.compile("npm\\s+(?:run\\s+)?([\\w:.-]+)").matcher(s.body());
                while (m.find()) {
                    String sibling = s.pkg() + ":" + m.group(1);
                    if (scripts.containsKey(sibling) && reached.add(sibling)) {
                        grew = true;
                    }
                }
            }
        }
        return reached;
    }

    /** The {@code run-*.mjs} file a script body invokes, if any — the unit of work behind the alias. */
    private static java.util.Optional<String> runnerNamedBy(String body) {
        Matcher m = Pattern.compile("(run-[\\w.-]+\\.mjs)").matcher(body);
        return m.find() ? java.util.Optional.of(m.group(1)) : java.util.Optional.empty();
    }

    private static String workflowText() throws IOException {
        StringBuilder sb = new StringBuilder();
        for (Path wf : walk(".yml")) {
            if (RepoPaths.hasSegments(wf, ".github", "workflows")) {
                sb.append(read(wf)).append('\n');
            }
        }
        return sb.toString();
    }

    // ---- Rule A: invocation ------------------------------------------------------------------------------------

    @Test
    void everyCheckEntryPointIsReachableFromAWorkflow() throws IOException {
        Map<String, Script> scripts = npmScripts();
        String workflows = workflowText();
        Set<String> reached = reachable(scripts, workflows);

        List<String> gates = scripts.values().stream()
                .filter(s -> isGateScript(s.name()))
                .map(Script::id)
                .toList();
        assertTrue(gates.size() >= 25, "expected the npm check scripts to be discovered, found " + gates.size());
        assertTrue(!workflows.isBlank() && workflows.length() > 2000, "the workflows were not read");

        // A runner is reached through the script that invokes it, never by a workflow naming the file.
        String reachedBodies = reached.stream().map(id -> scripts.get(id).body()).reduce("", (a, b) -> a + "\n" + b);

        List<String> unreached = new ArrayList<>();
        for (Script s : scripts.values()) {
            if (!isGateScript(s.name()) || exempt(s.pkg(), s.name()) || reached.contains(s.id())) {
                continue;
            }
            // Covered when the work it does is covered, not when its alias is typed: `test:browser-storage` runs the same
            // run-browser-storage.mjs that CI invokes as `test:browser-storage:soak`, so the check runs -- only the shorthand is unused.
            if (runnerNamedBy(s.body()).map(reachedBodies::contains).orElse(false)) {
                continue;
            }
            unreached.add(s.id());
        }

        List<Path> runners = walk(".mjs").stream()
                .filter(p -> p.getFileName().toString().startsWith("run-"))
                .filter(p -> RepoPaths.hasSegment(p, "e2e"))
                .toList();
        assertTrue(runners.size() >= 10, "expected the browser runners to be discovered, found " + runners.size());
        for (Path r : runners) {
            if (!reachedBodies.contains(r.getFileName().toString())) {
                unreached.add(REPO.relativize(r).toString());
            }
        }

        assertEquals(List.of(), unreached,
                "these checks exist and no workflow reaches them, so their existence is not coverage — invoke them "
                        + "from a workflow, or add an exemption to InvocationInventoryTest#exempt with its reason");
    }

    /**
     * Anti-vacuity for the transitive edge, and the reason it is a separate test. If the workflow → script → file
     * resolution silently stopped working, the assertion above would fail loudly — but if it were quietly widened
     * to reach everything, it would pass while checking nothing. This pins the middle: runners must be reached
     * <em>through</em> a script body, and some script must be reached <em>through</em> another script.
     */
    @Test
    void theTransitiveEdgeActuallyResolvesSomething() throws IOException {
        Map<String, Script> scripts = npmScripts();
        String workflows = workflowText();

        Set<String> direct = new LinkedHashSet<>();
        for (Script s : scripts.values()) {
            String pattern = "--prefix\\s+" + Pattern.quote(s.pkg()) + "\\s+(?:run\\s+)?" + Pattern.quote(s.name())
                    + "(?![\\w:.-])";
            if (Pattern.compile(pattern).matcher(workflows).find()) {
                direct.add(s.id());
            }
        }
        Set<String> reached = reachable(scripts, workflows);

        assertTrue(direct.size() >= 10, "workflows should name several scripts directly, found " + direct.size());
        assertEquals(direct, reached,
                "a script is now reached through another script's body. That is fine, but this guard asserted the "
                        + "script -> script closure was inert; re-read it before widening the claim.");

        String directBodies = direct.stream().map(id -> scripts.get(id).body()).reduce("", (a, b) -> a + "\n" + b);
        long viaScript = walk(".mjs").stream()
                .filter(p -> p.getFileName().toString().startsWith("run-") && RepoPaths.hasSegment(p, "e2e"))
                .filter(p -> directBodies.contains(p.getFileName().toString()))
                .count();
        assertTrue(viaScript >= 10,
                "browser runners should be reached through the scripts that invoke them, found " + viaScript
                        + " — if this is 0 the runner check above is passing for the wrong reason");
    }

    // ---- Rule B: declaration -----------------------------------------------------------------------------------

    /** Gate key → number of {@code @Test} methods it gates, counted from the sources. */
    private static Map<String, Integer> gatedTestCounts() throws IOException {
        Map<String, Integer> counts = new TreeMap<>();
        Pattern onClass = Pattern.compile(
                "@EnabledIf(?:SystemProperty|EnvironmentVariable)\\(named\\s*=\\s*\"([^\"]+)\"[^)]*\\)\\s*"
                        + "(?:@\\w+[^\\n]*\\s*)*(?:final\\s+)?class\\b");
        Pattern anywhere = Pattern.compile(
                "@EnabledIf(?:SystemProperty|EnvironmentVariable)\\(named\\s*=\\s*\"([^\"]+)\"");
        for (Path java : walk(".java")) {
            String t = read(java);
            if (!t.contains("@EnabledIf")) {
                continue;
            }
            Matcher cls = onClass.matcher(t);
            if (cls.find()) {
                // A class-level gate disables every test in the class.
                int tests = t.split("@Test\\b", -1).length - 1;
                counts.merge(cls.group(1), tests, Integer::sum);
            } else {
                Matcher m = anywhere.matcher(t);
                while (m.find()) {
                    counts.merge(m.group(1), 1, Integer::sum);
                }
            }
        }
        return counts;
    }

    @Test
    void everyOptInGateIsDeclaredWithACountThatReconciles() throws IOException {
        Map<String, Integer> counts = gatedTestCounts();
        assertTrue(counts.size() >= 3, "expected the opt-in gates to be discovered, found " + counts);

        String map = read(REPO.resolve("docs/design/verification-map.md"));
        List<String> problems = new ArrayList<>();
        counts.forEach((key, tests) -> {
            // The gated-tier table: | <cell naming the gate> | <tests> | how to run it |
            Matcher row = Pattern.compile("\\|([^|\\n]*" + Pattern.quote(key) + "[^|\\n]*)\\|\\s*\\**(\\d+)\\**\\s*\\|")
                    .matcher(map);
            if (!row.find()) {
                problems.add(key + ": no row in the gated table — an opt-in tier nobody can find is a tier "
                        + "nobody notices is shut");
            } else if (Integer.parseInt(row.group(2)) != tests) {
                problems.add(key + ": the map says " + row.group(2) + " test(s), the sources gate " + tests);
            }
        });

        assertEquals(List.of(), problems,
                "docs/design/verification-map.md is the document whose job is 'what is gated and how to enable "
                        + "it'; these gates are not declared there, or its count no longer reconciles");
    }

    /**
     * The map's <b>skip table</b> — how many tests each reactor skips — reconciles with the gate counts.
     *
     * <h2>Why this exists, which is the same reason the check above does</h2>
     * {@link #everyOptInGateIsDeclaredWithACountThatReconciles} guards the {@code | Tests |} column of the gated
     * table. Beside that table sits a paragraph stating what a reactor actually skips with each gate open, and
     * <b>nothing guarded it</b>: it said the ungated reactor skipped 37 when the real figure had reached 54, and
     * it had been drifting for as long as gated tests had been accumulating. The column was right the whole
     * time, three lines away, because the column had a test.
     *
     * <p>So the table below is checked the way the ledger's arithmetic is: recomputed rather than trusted. Each
     * row is a measurement — three real reactors, which is why the paragraph states a date — but every row is
     * <em>predicted</em> by the gate counts, and a prediction that stops matching means either a gate moved or
     * the measurement went stale. Both are worth a red build; neither is visible by reading.
     *
     * <p>What it cannot check is that somebody actually ran the reactors. A stated skip count that matches the
     * sources could have been derived rather than measured, and this check would pass — which is why the
     * paragraph names its method and its date, and why those are the parts a reader should be sceptical of.
     */
    @Test
    void everyStatedGateSkipCountMatchesTheSources() throws IOException {
        Map<String, Integer> counts = gatedTestCounts();
        String map = read(REPO.resolve("docs/design/verification-map.md"));

        // The three rows of the skip table: | <reactor> | <integration> | <server> | **<total>** |
        Map<String, Integer> stated = new TreeMap<>();
        Matcher row = Pattern.compile(
                "\\|\\s*(ungated|`-Dvellum\\.(?:torture|bench)=true`)\\s*\\|\\s*(\\d+)\\s*\\|\\s*(\\d+)\\s*\\|\\s*\\**(\\d+)\\**\\s*\\|")
                .matcher(map);
        while (row.find()) {
            int integration = Integer.parseInt(row.group(2));
            int server = Integer.parseInt(row.group(3));
            int total = Integer.parseInt(row.group(4));
            assertEquals(integration + server, total,
                    "the skip table's own row does not add up: " + row.group(1) + " states " + integration
                            + " + " + server + " = " + total);
            stated.put(row.group(1).replace("`", "").replace("-Dvellum.", "").replace("=true", ""), total);
        }
        assertEquals(3, stated.size(),
                "expected the ungated/torture/bench rows of the skip table, found " + stated
                        + " — re-point this check before trusting the paragraph it guards");

        int ungated = stated.get("ungated");
        List<String> wrong = new ArrayList<>();
        for (String gate : List.of("torture", "bench")) {
            int carried = ungated - stated.get(gate);
            int declared = counts.getOrDefault("vellum." + gate, -1);
            if (carried != declared) {
                wrong.add("vellum." + gate + ": the skip table implies this gate carries " + carried
                        + " test(s) (" + ungated + " − " + stated.get(gate) + "), the sources gate " + declared);
            }
        }
        assertEquals(List.of(), wrong,
                "the skip counts in verification-map.md no longer reconcile with the gates in the sources. Two "
                        + "independent routes to the same number disagreeing means one of them moved: re-run the "
                        + "reactors and restate the table, or find the gate that changed: " + wrong);
    }
}
