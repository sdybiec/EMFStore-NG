package com.humanfactor.emf.repository.it.build;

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

    enum Verdict { YES, NO, UNKNOWN }

    private final Map<String, ClassFile> byName = new HashMap<>();
    private final Map<String, String> moduleOf = new HashMap<>();
    private final Map<String, Verdict> memo = new HashMap<>();
    private final Map<String, List<String>> unresolvedRoots = new TreeMap<>();

    /** Every module directory that has compiled output, including nested ones (the RCP bundles). */
    static List<Path> modulesWithClasses(Path repoRoot) throws IOException {
        List<Path> out = new ArrayList<>();
        try (Stream<Path> top = Files.list(repoRoot)) {
            for (Path dir : top.filter(Files::isDirectory).sorted().toList()) {
                if (Files.isDirectory(dir.resolve("target/classes"))) {
                    out.add(dir);
                    continue;
                }
                if (Files.isRegularFile(dir.resolve("pom.xml"))) {
                    try (Stream<Path> kids = Files.list(dir)) { // an aggregator: its children carry the classes
                        kids.filter(k -> Files.isDirectory(k.resolve("target/classes"))).sorted().forEach(out::add);
                    }
                }
            }
        }
        return out;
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
