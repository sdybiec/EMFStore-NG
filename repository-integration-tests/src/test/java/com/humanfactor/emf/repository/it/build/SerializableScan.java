package com.humanfactor.emf.repository.it.build;

import com.humanfactor.emf.repository.buildscan.ClassFile;
import com.humanfactor.emf.repository.buildscan.CompiledOutput;

import java.io.IOException;
import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Reads every module's compiled output and decides, per class, whether it is serializable and whether it pins its
 * {@code serialVersionUID}.
 *
 * <h2>The three-valued answer, which is the whole point</h2>
 * A supertype is resolved from the scan itself when it is one of this tree's own classes, and reflectively when it
 * is not — {@code java.lang.RuntimeException} and {@code java.util.AbstractList} are serializable, and a scan that
 * did not know it would call half the tree's exception classes clean. Some supertypes are neither: SWT widgets and
 * Eclipse handlers live in bundles that no test classpath here carries, and for a class descending from one of
 * those the honest answer is <b>not "no"</b> but "cannot tell".
 *
 * <p>So {@link Verdict} has three values and {@link #undetermined()} is reported separately rather than folded into
 * the clean pile. A prototype of this scan collapsed the third value into {@code false} — an unresolved supertype
 * came back null, null is falsy, and every class extending an unloadable type was silently declared safe. It
 * reported a clean tree, which is exactly what a broken scan and a healthy tree have in common.
 */
final class SerializableScan {

    /**
     * How <em>this</em> repository rebuilds stale compiled output, passed to
     * {@link CompiledOutput#requireFresh} by every build scan here.
     *
     * <p>It lives in this module and not in the library because it is not true anywhere else. The text was a
     * literal inside {@code CompiledOutput} until that class moved into {@code repository-buildscan} to be
     * published (ADR 0020), at which point a remedy naming {@code repository-rcp/pom.xml} became advice this
     * project was giving to adopters about a module they do not have. The parameter is the fix, and this is the
     * one place the project-specific half is written down.
     */
    static final String REBUILD = "  mvn -B -ntp install -DskipTests\n"
            + "  mvn -DskipTests -Ptycho -f repository-rcp/pom.xml verify   (the workbench is Tycho-only and "
            + "does NOT build in the default reactor — it is declared after this module, so a plain `mvn test` "
            + "reaches here with the previous build's bytecode)";

    enum Verdict { YES, NO, UNKNOWN }

    private final Map<String, ClassFile> byName = new HashMap<>();
    private final Map<String, String> moduleOf = new HashMap<>();
    private final Map<String, Verdict> memo = new HashMap<>();
    private final Map<String, List<String>> unresolvedRoots = new TreeMap<>();

    /**
     * Every module <b>this build builds</b> that has compiled output — the reactor, not the filesystem.
     *
     * <h2>Why the reactor and not simply every {@code target/classes} on disk</h2>
     * Walking the filesystem looks more thorough and is worse, because {@code target/classes} outlives the build
     * that made it. Three of this tree's module groups are not in the default reactor: the J2CL engines
     * ({@code vellum-engine-*}) sit behind {@code -Pweb-engine*} profiles, and the RCP bundles are Tycho-only. A
     * developer who has ever built those has stale class files on disk that {@code mvn clean install} does not
     * clean, because cleaning is also something the reactor does only for modules in it.
     *
     * <p>That is not hypothetical: a filesystem walk reported {@code AttributeOperation} and six of its siblings as
     * unpinned, from {@code vellum-engine-mergecore}. That module compiles <em>copies</em> of the core sources for
     * transpilation, the copies on that machine predated the day's pinning commits, and the scan was reporting a
     * fact about code that no longer existed. Worse, keying by class name let those copies <em>shadow</em> the real
     * ones, so the finding was both wrong and about the wrong file.
     *
     * <p>So the scan reads the root POM's {@code <modules>} — the direct children of {@code <project>}, which
     * excludes anything declared inside a {@code <profile>} — and recurses into aggregator modules the same way.
     * Coverage becomes exactly "what this build compiled", which is a smaller claim than "every module" and,
     * unlike that one, true.
     *
     * <p><b>It does NOT mean the class files match the sources beside them</b>, which is what this paragraph
     * used to claim — "the only set whose class files are known to match the sources in the tree". They are not
     * known to: {@code target/classes} outlives the build that made it, as the note above says two paragraphs
     * earlier, and a reported failure turned that contradiction into a wrong answer fifty lines long. Freshness
     * is {@link CompiledOutput#requireFresh}'s job and every caller of this method owes it.
     */
    static List<Path> modulesWithClasses(Path repoRoot) throws IOException {
        List<Path> out = new ArrayList<>();
        for (Path module : reactorModules(repoRoot, repoRoot)) {
            if (Files.isDirectory(module.resolve("target/classes"))) {
                out.add(module);
            }
        }
        return out;
    }

    /**
     * The module directories the build at {@code repoRoot} declares, compiled or not.
     *
     * <p>{@link #modulesWithClasses} answers "what did this build compile", which is the right question when the
     * scan's coverage is allowed to be whatever is there. {@link DisplayThreadTransportCallsTest} needs the other
     * one — "what should be there" — because a module missing from its call graph does not shrink its answer
     * visibly: an implementation absent from the hierarchy is an edge that is simply never drawn.
     */
    static List<Path> allDeclaredModules(Path repoRoot) throws IOException {
        return reactorModules(repoRoot, repoRoot);
    }

    /** The module directories the POM at {@code dir} declares outside any profile, transitively. */
    private static List<Path> reactorModules(Path repoRoot, Path dir) throws IOException {
        List<Path> out = new ArrayList<>();
        Path pom = dir.resolve("pom.xml");
        if (!Files.isRegularFile(pom)) {
            return out;
        }
        for (String name : declaredModules(pom)) {
            Path module = dir.resolve(name).normalize();
            if (Files.isDirectory(module)) {
                out.add(module);
                out.addAll(reactorModules(repoRoot, module)); // an aggregator carries the classes in its children
            }
        }
        return out;
    }

    /**
     * {@code /project/modules/module} only — a {@code <modules>} nested in a {@code <profile>} is not this build's.
     *
     * <p>Parsed rather than regexed for exactly that reason: the distinction between a module the default build
     * compiles and one a profile compiles is structural, and a text search cannot see it.
     */
    private static List<String> declaredModules(Path pom) throws IOException {
        List<String> names = new ArrayList<>();
        try {
            javax.xml.parsers.DocumentBuilderFactory factory =
                    javax.xml.parsers.DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            org.w3c.dom.Element project = factory.newDocumentBuilder().parse(pom.toFile()).getDocumentElement();
            for (org.w3c.dom.Node child = project.getFirstChild(); child != null;
                 child = child.getNextSibling()) {
                if (!"modules".equals(child.getNodeName())) {
                    continue;
                }
                for (org.w3c.dom.Node m = child.getFirstChild(); m != null; m = m.getNextSibling()) {
                    if ("module".equals(m.getNodeName())) {
                        names.add(m.getTextContent().trim());
                    }
                }
            }
        } catch (Exception unreadable) {
            throw new IOException("cannot read the module list from " + pom, unreadable);
        }
        return names;
    }

    SerializableScan(Path repoRoot, List<Path> modules) throws IOException {
        for (Path module : modules) {
            String name = repoRoot.relativize(module).toString();
            Path classes = module.resolve("target/classes");
            try (Stream<Path> files = Files.walk(classes)) {
                for (Path f : files.filter(p -> p.toString().endsWith(".class")).toList()) {
                    ClassFile cf = ClassFile.read(f);
                    if (cf != null && cf.name != null) {
                        byName.put(cf.name, cf);
                        moduleOf.put(cf.name, name);
                    }
                }
            }
        }
        // Classify eagerly. Everything below memoises, so laziness was tempting and wrong: unresolvedRoots is
        // populated as a side effect of resolving, so a caller that read it before asking for a verdict got an
        // empty map and read it as "nothing unresolved" rather than "nothing computed". That misreading cost a
        // deleted acknowledgement list before the undecided-class assertion contradicted it.
        byName.keySet().forEach(this::verdict);
    }

    int classCount() {
        return byName.size();
    }

    String moduleOf(String internalName) {
        return moduleOf.get(internalName);
    }

    /** Serializable classes that leave their identity to be computed, as {@code module -> binary names}. */
    Map<String, List<String>> unpinned() {
        return collect(Verdict.YES, cf -> !cf.pinsSerialVersionUid());
    }

    /** Classes whose ancestry could not be resolved, so neither answer can be given, as {@code module -> names}. */
    Map<String, List<String>> undetermined() {
        return collect(Verdict.UNKNOWN, cf -> true);
    }

    /** The supertypes that could not be resolved at all, and an example descendant of each. */
    Map<String, List<String>> unresolvedRoots() {
        return unresolvedRoots;
    }

    long serializableIn(String module) {
        return byName.values().stream()
                .filter(cf -> module.equals(moduleOf.get(cf.name)))
                .filter(cf -> !exempt(cf) && verdict(cf.name) == Verdict.YES)
                .count();
    }

    private Map<String, List<String>> collect(Verdict wanted, java.util.function.Predicate<ClassFile> extra) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        byName.values().stream()
                .filter(cf -> !exempt(cf) && verdict(cf.name) == wanted && extra.test(cf))
                .sorted(java.util.Comparator.comparing(cf -> cf.name))
                .forEach(cf -> out.computeIfAbsent(moduleOf.get(cf.name), m -> new ArrayList<>())
                        .add(cf.name.replace('/', '.')));
        return out;
    }

    /**
     * Enums serialize by name and records by their components; interfaces get no class descriptor.
     *
     * <p>Synthetic and anonymous classes are exempt too, and that is a real limitation rather than a tidy-up: an
     * anonymous {@code Serializable} subclass can be persisted and cannot practically declare a pinned value. The
     * scan reports how many it skipped so the exemption is visible instead of implied.
     */
    static boolean exempt(ClassFile cf) {
        return cf.isInterfaceEnumOrSynthetic() || cf.isRecord() || anonymous(cf.name);
    }

    static boolean anonymous(String internalName) {
        int dollar = internalName.lastIndexOf('$');
        return dollar >= 0 && dollar + 1 < internalName.length()
                && Character.isDigit(internalName.charAt(dollar + 1));
    }

    long anonymousSkipped() {
        return byName.values().stream().filter(cf -> anonymous(cf.name)).count();
    }

    Verdict verdict(String internalName) {
        return verdict(internalName, new java.util.HashSet<>());
    }

    private Verdict verdict(String internalName, java.util.Set<String> seen) {
        if (internalName == null || "java/lang/Object".equals(internalName)) {
            return Verdict.NO;
        }
        if ("java/io/Serializable".equals(internalName)) {
            return Verdict.YES;
        }
        Verdict cached = memo.get(internalName);
        if (cached != null) {
            return cached;
        }
        if (!seen.add(internalName)) {
            return Verdict.NO; // a cycle cannot introduce serializability
        }
        ClassFile cf = byName.get(internalName);
        Verdict result;
        if (cf != null) {
            result = verdict(cf.superName, seen);
            for (String i : cf.interfaces) {
                result = worse(result, verdict(i, seen));
                if (result == Verdict.YES) {
                    break;
                }
            }
        } else {
            result = reflectively(internalName);
        }
        memo.put(internalName, result);
        return result;
    }

    /** YES wins over UNKNOWN, which wins over NO — "one branch says serializable" settles it. */
    private static Verdict worse(Verdict a, Verdict b) {
        if (a == Verdict.YES || b == Verdict.YES) {
            return Verdict.YES;
        }
        return a == Verdict.UNKNOWN || b == Verdict.UNKNOWN ? Verdict.UNKNOWN : Verdict.NO;
    }

    /** A supertype outside this tree: the JDK always answers, a bundle on no classpath here does not. */
    private Verdict reflectively(String internalName) {
        try {
            Class<?> c = Class.forName(internalName.replace('/', '.'), false,
                    SerializableScan.class.getClassLoader());
            return Serializable.class.isAssignableFrom(c) ? Verdict.YES : Verdict.NO;
        } catch (Throwable absent) {
            unresolvedRoots.computeIfAbsent(internalName.replace('/', '.'), k -> new ArrayList<>());
            return Verdict.UNKNOWN;
        }
    }
}
