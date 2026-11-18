package com.humanfactor.emf.repository.buildscan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
 * the workbench is Tycho-only, so a default-reactor run reached these scans with whatever the last
 * {@code -Ptycho verify} left behind — on that machine, bytecode a month old.
 *
 * <p>The scans that read workbench bytecode have since moved to the end of the Tycho build
 * ({@code repository-rcp/workbench-scan-tests}), after the bundles they read are compiled, so a default build no
 * longer reads that output at all. This check still guards every module those scans read that the Tycho build
 * does <em>not</em> compile: the client tiers, installed by an earlier {@code mvn install}.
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

    /**
     * What {@link #ghosts} found: how many class files it read, and the ghosts by module.
     *
     * @param classFiles the {@code .class} files read, so a caller can refuse a walk that reached nothing
     * @param byModule   each module that holds a ghost, mapped to the sources its ghosts name, as
     *                   {@code a/b/Foo.java}; empty when every class has its source
     */
    public record Ghosts(int classFiles, SortedMap<Path, SortedSet<String>> byModule) {
    }

    /**
     * The compiled classes in each module's {@code target/classes} whose {@code .java} is gone: <b>ghosts</b>.
     *
     * <p>Moving or deleting a class is the ordinary way to make one. The new output appears, the old is never
     * swept, and {@code mvn install} does not remove it, so every scan that reads bytecode goes on grading it as
     * real code. {@link #requireFresh} cannot see this: it compares a module's newest class with its newest
     * source, and a ghost is older than both.
     *
     * <p>{@code a/b/Foo$1.class} and {@code a/b/Foo$Bar.class} both come from {@code a/b/Foo.java}. A module's
     * sources are looked for under Maven's layout ({@code src/main/java}), Tycho's ({@code src}), every directory
     * under {@code target/generated-sources}, and every root its own POM adds with
     * {@code build-helper-maven-plugin}'s {@code add-source}. A module with output and none of those roots has
     * every class reported, which is the loud outcome: a layout this does not understand is refused, not skipped.
     * A module with no {@code target/classes} is skipped; absence is the caller's question.
     */
    public static Ghosts ghosts(List<Path> modules) throws IOException {
        int scanned = 0;
        SortedMap<Path, SortedSet<String>> ghosts = new TreeMap<>();
        for (Path module : modules) {
            Path classes = module.resolve("target").resolve("classes");
            if (!Files.isDirectory(classes)) {
                continue;
            }
            List<Path> sourceRoots = sourceRootsOf(module);
            try (Stream<Path> walk = Files.walk(classes)) {
                for (Path classFile : walk.filter(p -> p.getFileName().toString().endsWith(".class")).toList()) {
                    scanned++;
                    Path wanted = sourceOf(classes.relativize(classFile));
                    if (sourceRoots.stream().noneMatch(root -> Files.exists(root.resolve(wanted)))) {
                        ghosts.computeIfAbsent(module, m -> new TreeSet<>())
                                .add(wanted.toString().replace('\\', '/'));
                    }
                }
            }
        }
        return new Ghosts(scanned, Collections.unmodifiableSortedMap(ghosts));
    }

    /**
     * What {@link #missingAuxiliaries} found: how much it read, and what is missing by output directory.
     *
     * @param classFiles  the {@code .class} files read
     * @param auxiliaries the auxiliary-class references examined, so a caller can refuse a reader that compared
     *                    nothing: every file can be opened and still yield no {@code InnerClasses} entries
     * @param byOutput    each output directory with a missing auxiliary, mapped to the internal names missing
     */
    public record MissingAuxiliaries(int classFiles, int auxiliaries, SortedMap<Path, SortedSet<String>> byOutput) {
    }

    /**
     * The auxiliary classes that compiled classes name as their own and that are not on disk beside them.
     *
     * <p>javac writes a class's own nested, anonymous and local classes, and its synthetic switch-maps, into the
     * {@code InnerClasses} attribute, which is the list the JVM resolves against. Outer present and
     * {@code Outer$1} missing is a partial output directory: the first test that touches it throws
     * {@code NoClassDefFoundError}, against whichever test that happens to be. An incremental compile does not
     * repair it, because the compiler's staleness check maps {@code Foo.java} to {@code Foo.class} only.
     *
     * <p>Only names under the reading class's own {@code $} are owed: a nested type it merely refers to, such as
     * {@code java/util/Map$Entry}, is somebody else's.
     */
    public static MissingAuxiliaries missingAuxiliaries(List<Path> outputDirectories) throws IOException {
        int walked = 0;
        int auxiliaries = 0;
        SortedMap<Path, SortedSet<String>> missing = new TreeMap<>();
        for (Path output : outputDirectories) {
            if (!Files.isDirectory(output)) {
                continue;
            }
            try (Stream<Path> tree = Files.walk(output)) {
                for (Path file : tree.filter(p -> p.getFileName().toString().endsWith(".class")).toList()) {
                    ClassFile read = ClassFile.read(file);
                    walked++;
                    if (read == null) {
                        continue;
                    }
                    for (String inner : read.innerClasses) {
                        if (!inner.startsWith(read.name + "$")) {
                            continue;
                        }
                        auxiliaries++;
                        if (!Files.exists(output.resolve(inner + ".class"))) {
                            missing.computeIfAbsent(output, o -> new TreeSet<>()).add(inner);
                        }
                    }
                }
            }
        }
        return new MissingAuxiliaries(walked, auxiliaries, Collections.unmodifiableSortedMap(missing));
    }

    /** The source a class file was compiled from: {@code a/b/Foo$1.class} comes from {@code a/b/Foo.java}. */
    private static Path sourceOf(Path classFileRelativeToOutput) {
        String name = classFileRelativeToOutput.getFileName().toString();
        String outer = name.substring(0, name.length() - ".class".length());
        int nested = outer.indexOf('$');
        if (nested >= 0) {
            outer = outer.substring(0, nested);
        }
        Path parent = classFileRelativeToOutput.getParent();
        Path source = Path.of(outer + ".java");
        return parent == null ? source : parent.resolve(source);
    }

    /**
     * Where a module's {@code .java} files live: Maven's layout, Tycho's, anything generated, and any root the
     * module's own POM adds.
     *
     * <p><b>The declared roots were missing until a Windows workspace reported 133 ghosts that were not.</b> A
     * module that copies sources into {@code target/browser-src} and adds that as a source root, but skips its
     * own compile, had no {@code target/classes} for a Maven build to see; an IDE that imports it honours the
     * added root, compiles the copies, and every one read as a class whose source was gone. Reading the POM's
     * declaration rather than listing such directories keeps the next module of that shape from repeating it.
     */
    private static List<Path> sourceRootsOf(Path module) throws IOException {
        List<Path> roots = new ArrayList<>();
        for (String candidate : List.of("src/main/java", "src")) {
            Path root = module.resolve(candidate);
            if (Files.isDirectory(root)) {
                roots.add(root);
            }
        }
        Path generated = module.resolve("target").resolve("generated-sources");
        if (Files.isDirectory(generated)) {
            try (Stream<Path> kinds = Files.list(generated)) {
                kinds.filter(Files::isDirectory).forEach(roots::add);
            }
        }
        roots.addAll(declaredSourceRoots(module));
        return roots;
    }

    /**
     * The roots {@code module}'s POM adds with {@code build-helper-maven-plugin}'s {@code add-source} goal,
     * resolved through that POM's own {@code <properties>} and Maven's two directory properties. An
     * {@code add-test-source} root compiles to {@code test-classes} and is not one of these. A root whose
     * expression does not resolve here is left out rather than guessed, so its classes are reported.
     */
    private static List<Path> declaredSourceRoots(Path module) throws IOException {
        Path pom = module.resolve("pom.xml");
        if (!Files.isRegularFile(pom)) {
            return List.of();
        }
        String xml = Files.readString(pom);
        Map<String, String> properties = new HashMap<>();
        properties.put("project.basedir", module.toString());
        properties.put("basedir", module.toString());
        properties.put("project.build.directory", module.resolve("target").toString());
        Matcher block = Pattern.compile("(?s)<properties>(.*?)</properties>").matcher(xml);
        if (block.find()) {
            Matcher property = Pattern.compile("<([\\w.-]+)>([^<]*)</\\1>").matcher(block.group(1));
            while (property.find()) {
                properties.putIfAbsent(property.group(1), property.group(2).trim());
            }
        }
        List<Path> roots = new ArrayList<>();
        Matcher plugin = Pattern.compile("(?s)<artifactId>build-helper-maven-plugin</artifactId>(.*?)</plugin>")
                .matcher(xml);
        while (plugin.find()) {
            Matcher execution = Pattern.compile("(?s)<execution>(.*?)</execution>").matcher(plugin.group(1));
            while (execution.find()) {
                if (!execution.group(1).contains("<goal>add-source</goal>")) {
                    continue;
                }
                Matcher source = Pattern.compile("<source>([^<]+)</source>").matcher(execution.group(1));
                while (source.find()) {
                    String resolved = interpolate(source.group(1).trim(), properties);
                    if (!resolved.contains("${")) {
                        roots.add(module.resolve(resolved).normalize());
                    }
                }
            }
        }
        return roots;
    }

    /** {@code ${name}} replaced from {@code properties}, repeatedly, so a property defined by another resolves. */
    private static String interpolate(String expression, Map<String, String> properties) {
        String value = expression;
        for (int depth = 0; depth < 10 && value.contains("${"); depth++) {
            Matcher reference = Pattern.compile("\\$\\{([^}]+)}").matcher(value);
            StringBuilder next = new StringBuilder();
            while (reference.find()) {
                String replacement = properties.get(reference.group(1));
                reference.appendReplacement(next,
                        Matcher.quoteReplacement(replacement != null ? replacement : reference.group()));
            }
            reference.appendTail(next);
            if (next.toString().equals(value)) {
                break;
            }
            value = next.toString();
        }
        return value;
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
