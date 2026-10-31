package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.nio.file.attribute.BasicFileAttributes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Every version literal the release gate checks is one the bump can rewrite.</b>
 *
 * <h2>The hole this closes, which cost a sweep and a round trip to find</h2>
 *
 * {@code ReleaseGate} asks whether every stated version <em>agrees now</em>. That is not the same question as
 * whether anything will still agree after a release. A literal joining one of this project's artifact ids to
 * the current version passes the gate on the day it is written and fails on the day someone tags, because the
 * bump's Ant half rewrites exactly two filename patterns:
 *
 * <ul>
 *   <li>the engine bundle's own directory, across {@code **}{@code /*.mjs,**}{@code /*.ts,**}{@code /*.js}</li>
 *   <li>the server jar's name, across {@code **}{@code /*.java}</li>
 * </ul>
 *
 * Anything else is a surface nothing maintains: a core jar named in a {@code .ts} fixture, a bundle path in a
 * new script, or — structurally, and not merely as an accident waiting to happen — <b>any literal at all in a
 * {@code .json} file</b>, since the gate scans {@code .json} and no bump rule covers that extension.
 *
 * <p>Two such surfaces were added to this repository in one afternoon and neither the vitest tier, the
 * typecheck nor the docs pass could see either. The gate caught the first only because its version happened
 * not to match; the second agreed by coincidence and took a bump round trip to expose. <b>This test is the
 * cheap version of that round trip</b>: it asks the same question without rewriting 72 files, and it would have
 * failed on both the moment they were written.
 *
 * <h2>Both sides are derived, and the scope is the gate's rather than one of this test's choosing</h2>
 *
 * The artifact ids come from the module poms by the gate's own anchor — an {@code <artifactId>} after a
 * {@code </parent>}, so the root aggregator is not one — and the files are the five extensions the gate scans,
 * minus the two exclusions it applies: {@code tools/}, which is why the gate does not flag the historical
 * example in its own source, and the three vendored EMF example bundles that carry foreign version lines.
 *
 * <p><b>Deliberately a second reader of one authority, which is not the same as a second copy of a list.</b>
 * {@code ReleaseGate} is a single-file tool outside any module's source path and cannot be imported, so the
 * derivation is repeated here. Both derive from the poms; neither hand-keeps anything. That is the arrangement
 * this repository already chose for the browser tier counts — a Java reader and a TypeScript reader of one
 * published figure, so that a drifting parser turns one of them red — and the floors below are what make a
 * parser that silently stops matching fail rather than agree.
 *
 * <p>The rules are read from the root pom rather than restated, for the same reason. A third pattern added to
 * the bump widens what this test accepts, automatically and with no edit here.
 *
 * <h2>What it does not assert</h2>
 *
 * Markdown is out of scope in both the gate and the bump, and that is deliberate on the bump's side — its own
 * comment says a CHANGELOG "names versions that already shipped and must not be rewritten". So a version in
 * prose is not a surface, and this test says nothing about one.
 *
 * <p>It also does not check that a covered literal is <em>correct</em> today. That is exactly what the gate
 * does, and duplicating it here would be the second copy this class's own javadoc argues against.
 */
@Tag("docs")
class EveryVersionLiteralIsRewrittenByTheBumpTest {

    /** The gate's anchor: a module's own artifactId is the one that follows its {@code </parent>}. */
    private static final Pattern MODULE_ARTIFACT =
            Pattern.compile("(?s)</parent>\\s*<artifactId>([^<]+)</artifactId>");

    /** The file extensions {@code ReleaseGate} scans for version-bearing artifact paths. */
    private static final List<String> SCANNED = List.of(".mjs", ".js", ".ts", ".java", ".json");

    /** The gate's own exclusions, mirrored so this test cannot be stricter than the release process. */
    private static final Set<String> FOREIGN = Set.of(
            "repository-rcp/org.eclipse.emf.examples.library",
            "repository-rcp/org.eclipse.emf.examples.library.edit",
            "repository-rcp/org.eclipse.emf.examples.library.editor");

    /** One {@code <replaceregexp match="<prefix>-\d+\.\d+\.\d+" …>} in the bump profile. */
    private static final Pattern BUMP_RULE = Pattern.compile(
            "<replaceregexp\\s+match=\"([A-Za-z0-9.\\-]+?)-\\\\d\\+\\\\\\.\\\\d\\+\\\\\\.\\\\d\\+\"");

    /** The {@code includes} of the fileset that follows a rule. */
    private static final Pattern RULE_INCLUDES = Pattern.compile("includes=\"([^\"]+)\"");

    /** The {@code excludes} of that same fileset. */
    private static final Pattern RULE_EXCLUDES = Pattern.compile("excludes=\"([^\"]+)\"");

    @Test
    void everyVersionBearingLiteralSitsWhereTheBumpWillRewriteIt() throws IOException {
        Path root = repoRoot();
        Map<String, Set<String>> rules = bumpRules(root).byPrefix();
        assertTrue(rules.size() >= 2,
                "parsed only " + rules.keySet() + " filename rules out of the bump profile. Either the profile "
                        + "lost them -- in which case a release no longer rewrites built-artifact names at all -- "
                        + "or this scan stopped matching their spelling, in which case it accepts everything. "
                        + "The rules are in the `bump` profile in the reactor pom.");

        Tree tree = walkOnce(root);
        Set<String> artifacts = tree.artifactIds();
        assertTrue(artifacts.size() >= 20,
                "found only " + artifacts.size() + " module artifact ids, so the pattern below matches almost "
                        + "nothing and this test would pass on a tree full of unmaintained literals");

        Pattern naming = Pattern.compile("(" + alternation(artifacts) + ")-(\\d+\\.\\d+\\.\\d+(?:-SNAPSHOT)?)");
        List<String> unmaintained = new ArrayList<>();
        int covered = 0;

        for (Path file : tree.scanned()) {
            String relative = RepoPaths.slashed(root.relativize(file));
            if (relative.startsWith("tools/") || FOREIGN.stream().anyMatch(relative::startsWith)) {
                continue;
            }
            String extension = relative.substring(relative.lastIndexOf('.'));
            Matcher hit = naming.matcher(Files.readString(file, StandardCharsets.UTF_8));
            while (hit.find()) {
                if (rules.getOrDefault(hit.group(1), Set.of()).contains(extension)) {
                    covered++;
                } else {
                    unmaintained.add(relative + " says " + hit.group(1) + "-" + hit.group(2));
                }
            }
        }

        assertTrue(covered >= 5,
                "only " + covered + " rewritable version literal(s) found in " + SCANNED + ". The tree has "
                        + "always had several -- the engine bundle directory in six scripts, the server jar in "
                        + "one test -- so a count this low means the scan is looking in the wrong place and a "
                        + "clean result from it means nothing");

        assertEquals(List.of(), unmaintained,
                "a version literal names one of this project's artifacts in a file no bump rule rewrites. It "
                        + "agrees with the project today, which is all ReleaseGate asks, and it will disagree on "
                        + "the day someone tags -- a green gate and a broken release. Either move the literal to "
                        + "a file an existing rule covers, replace it with a <module>-<version> placeholder or a "
                        + "name that is not one of ours, or add a rule to the `bump` profile in the reactor pom: "
                        + unmaintained);
    }

    /**
     * The bump's filename rules as {prefix → extensions}. Read from the pom so that adding a third rule widens
     * what the test above accepts without anyone editing this file.
     *
     * <p>Each rule's {@code includes} is a comma-separated Ant pattern list such as
     * {@code **}{@code /*.mjs,**}{@code /*.ts}; only the extension is taken from it, because that is the only
     * part the comparison needs and parsing Ant globs properly would be a second implementation of Ant.
     *
     * <p><b>So the raw patterns come back too, and the test asserts the precondition that makes this reading
     * exact</b> — see {@link #theScanStillUnderstandsHowTheBumpRulesAreScoped}. Taking the extension is faithful
     * only while every pattern is whole-tree; a pattern narrowed by directory would be read as covering its
     * extension everywhere, and the guard would then accept a literal the bump misses. That weakness was
     * recorded as open when this class landed. Asserting the precondition closes it without implementing Ant,
     * which is the trade this repository makes elsewhere for the same reason the engine bundle's guard watches
     * whole source roots rather than the pom's include closure.
     */
    private record BumpRules(Map<String, Set<String>> byPrefix, List<String> patterns, List<String> excluded) { }

    private static BumpRules bumpRules(Path root) throws IOException {
        String pom = Files.readString(root.resolve("pom.xml"), StandardCharsets.UTF_8);
        Map<String, Set<String>> rules = new LinkedHashMap<>();
        List<String> patterns = new ArrayList<>();
        List<String> excluded = new ArrayList<>();
        Matcher each = BUMP_RULE.matcher(pom);
        while (each.find()) {
            Matcher includes = RULE_INCLUDES.matcher(pom);
            Set<String> extensions = new LinkedHashSet<>();
            if (includes.find(each.end())) {
                for (String pattern : includes.group(1).split(",")) {
                    String trimmed = pattern.trim();
                    patterns.add(trimmed);
                    int dot = trimmed.lastIndexOf('.');
                    if (dot >= 0) {
                        extensions.add(trimmed.substring(dot));
                    }
                }
            }
            Matcher excludes = RULE_EXCLUDES.matcher(pom);
            if (excludes.find(each.end())) {
                for (String pattern : excludes.group(1).split(",")) {
                    excluded.add(pattern.trim());
                }
            }
            rules.put(each.group(1), extensions);
        }
        return new BumpRules(rules, patterns, excluded);
    }

    /** {@code **}{@code /*.ext} and nothing narrower — the shape under which taking the extension is exact. */
    private static final Pattern WHOLE_TREE = Pattern.compile("\\*\\*/\\*\\.[A-Za-z0-9]+");

    /** {@code **}{@code /<dir>/**} — a whole-directory exclusion, the only shape this scan can account for. */
    private static final Pattern EXCLUDED_DIR = Pattern.compile("\\*\\*/([^/*]+)/\\*\\*");

    /**
     * <b>The precondition, asserted rather than assumed.</b>
     *
     * <p>The test above compares a file's extension against the extensions a rule's {@code includes} mentions.
     * That is exact while every pattern covers the whole tree, and wrong in the permissive direction the moment
     * one does not: {@code includes="vellum-client-web/**}{@code /*.ts"} mentions {@code .ts}, so every `.ts`
     * literal anywhere would be read as rewritable while the bump touched one directory. An under-refusing
     * freshness-style guard is the failure this whole family exists to prevent, and it would have been silent.
     *
     * <p>No rule is written that way today, so this fails only if someone narrows one — at which point the
     * honest answer is that the scan's model no longer describes the rules, and the message says so rather than
     * leaving a future reader to find out from a broken release.
     *
     * <h2>And the same claim from the other side, which the first version left open</h2>
     *
     * The previous entry recorded it: *"this reads only `includes`, not `excludes`, and an `excludes` narrowed
     * to carve out a directory would reopen the same hole from the other side."* It would — a directory the bump
     * refuses to touch, still walked by this scan, makes every literal inside it look rewritable.
     *
     * <p>The asymmetry is why it needed its own treatment rather than the same regex. An {@code includes}
     * narrowed <em>by directory</em> is the defect; an {@code excludes} <b>is</b> a directory by nature —
     * `**`&#47;`node_modules/**` and the rest — so the question is not whether it names one but whether this
     * scan already prunes the one it names. Both of the bump's exclusions resolve to directories in
     * {@link #PRUNED}, so the two agree today, and an exclusion added for a directory the walk still enters
     * fails here with the remedy named.
     */
    @Test
    void theScanStillUnderstandsHowTheBumpRulesAreScoped() throws IOException {
        BumpRules parsed = bumpRules(repoRoot());
        List<String> patterns = parsed.patterns();
        assertTrue(patterns.size() >= 4,
                "parsed only " + patterns + " include patterns out of the bump profile, so the check below has "
                        + "almost nothing to verify and the scan's model is unverified");

        List<String> narrowed = patterns.stream().filter(p -> !WHOLE_TREE.matcher(p).matches()).toList();
        assertEquals(List.of(), narrowed,
                "a bump rule is scoped to something narrower than an extension across the whole tree, and this "
                        + "class reads only the extension -- so it would report those files' literals as "
                        + "rewritable everywhere while the bump rewrote them in one place. Either widen the rule "
                        + "or teach this scan to match the pattern against each path, which means matching Ant "
                        + "globs: " + narrowed);

        assertTrue(parsed.excluded().size() >= 3,
                "parsed only " + parsed.excluded() + " exclude patterns, so the agreement checked below is "
                        + "between this scan and almost nothing");

        List<String> unaccounted = new ArrayList<>();
        for (String pattern : parsed.excluded()) {
            Matcher dir = EXCLUDED_DIR.matcher(pattern);
            if (!dir.matches()) {
                unaccounted.add(pattern + " (not a whole-directory exclusion)");
            } else if (!PRUNED.contains(dir.group(1))) {
                unaccounted.add(pattern + " (a directory this scan still walks)");
            }
        }
        assertEquals(List.of(), unaccounted,
                "a bump rule excludes something this scan does not account for. The scan walks the tree itself, "
                        + "so a directory the bump refuses to rewrite but the walk still enters makes every "
                        + "version literal inside it look rewritable -- the same under-refusal as a narrowed "
                        + "include, reached from the other side. Add the directory to PRUNED here, or teach this "
                        + "scan to evaluate the exclusion against each path: " + unaccounted);
    }

    /** Directories with nothing to say about either half, pruned rather than walked and filtered. */
    private static final Set<String> PRUNED = Set.of("node_modules", "target", "dist", ".git");

    /**
     * One traversal for both halves, <b>pruning</b> rather than filtering.
     *
     * <p>Written first with two {@code Files.walk} streams and the usual per-path filters, which is the idiom
     * the sibling scans in this package use, and it cost <b>7.9 s warm</b> — about a fifth of the whole
     * docs-tagged pass, for a check that reads eleven literals. {@code Files.walk} cannot prune: it visits every
     * entry under {@code node_modules} and {@code .git} and only then discards them, so almost all of that time
     * was spent enumerating directories whose contents are thrown away. {@code walkFileTree} can say
     * {@code SKIP_SUBTREE}, and the same answer comes back in a fraction of it.
     */
    private record Tree(Set<String> artifactIds, List<Path> scanned) { }

    private static Tree walkOnce(Path root) throws IOException {
        Set<String> ids = new LinkedHashSet<>();
        List<Path> scanned = new ArrayList<>();
        Files.walkFileTree(root, new java.nio.file.SimpleFileVisitor<Path>() {
            @Override
            public java.nio.file.FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                return PRUNED.contains(dir.getFileName().toString())
                        ? java.nio.file.FileVisitResult.SKIP_SUBTREE
                        : java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                    throws IOException {
                String name = file.getFileName().toString();
                if (name.equals("pom.xml")) {
                    Matcher stated = MODULE_ARTIFACT.matcher(Files.readString(file, StandardCharsets.UTF_8));
                    if (stated.find()) {
                        ids.add(stated.group(1));
                    }
                } else if (SCANNED.stream().anyMatch(name::endsWith)) {
                    scanned.add(file);
                }
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
        return new Tree(ids, scanned);
    }

    /** Longest first, so {@code repository-clientkit-emf} is not matched as {@code repository-clientkit}. */
    private static String alternation(Set<String> artifacts) {
        return artifacts.stream()
                .sorted(Comparator.comparingInt(String::length).reversed().thenComparing(x -> x))
                .map(Pattern::quote)
                .reduce((a, b) -> a + "|" + b)
                .orElseThrow();
    }

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("docs/design/README.md"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("cannot locate the repository root from " + Path.of("").toAbsolutePath());
        }
        return dir;
    }
}
