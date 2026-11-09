package com.humanfactor.emf.repository.buildscan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Whether the {@code target/classes} a bytecode scan is about to read still matches the sources beside it.
 *
 * <h2>The failure this exists for, which was reported rather than imagined</h2>
 * A full-reactor {@code mvn test} on a developer machine failed {@link DisplayThreadTransportCallsTest} with
 * <b>49 unacknowledged entry points and two withdrawn detached-callback declarations</b>, naming handlers this
 * project fixed and recorded as gone long ago. Nothing had regressed. The reactor summary said why: the
 * {@code Vellum Workbench (RCP)} module was <b>SKIPPED</b>.
 *
 * <p>{@code repository-rcp} is declared <b>after</b> {@code repository-integration-tests} in the root POM, and
 * the workbench is Tycho-only, so a default-reactor run reaches these scans with whatever the last
 * {@code -Ptycho verify} left behind — on that machine, bytecode a month old.
 *
 * <h2>Why presence is not freshness, which one scan here asserted outright</h2>
 * Every scan in this package guards <em>absence</em> — a module count floor, a class count floor, an
 * {@code assumeTrue}, an {@code unresolved()} set. None guarded staleness, and
 * {@link SerializableScan#modulesWithClasses} went further and claimed the opposite in its own javadoc:
 * coverage from compiled output <i>"becomes exactly what this build compiled, which is the only set whose class
 * files are known to match the sources in the tree"</i>. Presence does not imply matching. The same file says
 * so two paragraphs away — {@code target/classes} <i>"outlives the build that made it"</i> — which is the
 * observation that makes the claim false.
 *
 * <h2>A refusal, not a skip</h2>
 * {@code CLAUDE.md}'s rule is that a check may be skipped only when a <b>probe</b> says the machine lacks what
 * it needs. Stale output is not a missing capability; it is an answer about code that is not in the tree, which
 * is the whole failure this guard family exists to prevent. The engine bundle, the server dist and the
 * {@code file:}-linked JS dists all refuse for exactly this reason. Workbench bytecode was the one compiled
 * surface with no such guard, and the rule had been written into the design ledger three times as something a
 * reader must remember — then arrived on someone else's machine, where that helps nobody.
 */
public final class CompiledOutput {

    private CompiledOutput() {
    }

    /**
     * Refuse when any of {@code modules} has {@code target/classes} older than its own sources.
     *
     * <p>A module with no compiled output is <b>skipped here</b>, not failed: absence is a different question
     * and each caller already answers it its own way — a floor, an {@code assumeTrue}, or an explicit
     * uncompiled-module list. This method is only about output that is present and wrong, which is the worse
     * case because the answer comes back looking confident.
     *
     * <p>Sources are the {@code .java} under {@code src}, excluding {@code src/test} — test sources do not
     * reach {@code target/classes} — which is both Maven's layout ({@code src/main/java}) and Tycho's
     * ({@code src}) without needing to know which.
     */
    public static void requireFresh(Path repoRoot, List<Path> modules, String remedy) throws IOException {
        List<String> stale = stale(repoRoot, modules);
        if (!stale.isEmpty()) {
            throw new IllegalStateException(
                    "these modules' compiled output is OLDER THAN THEIR SOURCES, so this scan would grade code "
                            + "that is not in the tree and would do it confidently. Rebuild and run it again:\n"
                            + remedy + "\nStale:\n  " + String.join("\n  ", stale));
        }
    }

    /**
     * The same question as {@link #requireFresh}, answered as <b>data</b>: one complaint per module whose
     * {@code target/classes} is older than its own sources, empty when every module is fresh.
     *
     * <p>This is the form to call from anything that is not a test. Nothing in this library asserts or depends
     * on an assertion library — see this module's POM for why that is a contract rather than a convenience —
     * so a caller that wants a failure either uses {@code requireFresh} and catches nothing, or asserts on this
     * list with whatever framework it already has.
     */
    public static List<String> stale(Path repoRoot, List<Path> modules) throws IOException {
        List<String> stale = new ArrayList<>();
        for (Path module : modules) {
            Path classes = module.resolve("target").resolve("classes");
            if (!Files.isDirectory(classes)) {
                continue;
            }
            Path sources = module.resolve("src");
            Path newestSource = newestUnder(sources, ".java", sources.resolve("test"));
            if (newestSource == null) {
                continue;
            }
            Path newestClass = newestUnder(classes, ".class", null);
            if (newestClass == null
                    || Files.getLastModifiedTime(newestSource).compareTo(
                            Files.getLastModifiedTime(newestClass)) > 0) {
                stale.add(repoRoot.relativize(module) + " — newer than its classes: "
                        + repoRoot.relativize(newestSource));
            }
        }
        return stale;
    }

    /** The most recently modified file under {@code tree} with {@code suffix}, skipping {@code excluding}. */
    private static Path newestUnder(Path tree, String suffix, Path excluding) throws IOException {
        if (!Files.isDirectory(tree)) {
            return null;
        }
        try (Stream<Path> walk = Files.walk(tree)) {
            Path newest = null;
            long newestAt = Long.MIN_VALUE;
            for (Path candidate : walk.filter(p -> p.getFileName().toString().endsWith(suffix))
                    .filter(p -> excluding == null || !p.startsWith(excluding)).toList()) {
                long at = Files.getLastModifiedTime(candidate).toMillis();
                if (at > newestAt) {
                    newestAt = at;
                    newest = candidate;
                }
            }
            return newest;
        }
    }
}
