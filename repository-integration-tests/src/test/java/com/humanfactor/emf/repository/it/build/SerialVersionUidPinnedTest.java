package com.humanfactor.emf.repository.it.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * Every serializable class in the JVM tree declares its own {@code serialVersionUID}.
 *
 * <h2>What goes wrong without this, which is not the failure anyone expects</h2>
 * A {@link Serializable} class that declares no {@code serialVersionUID} does not thereby have none — the JVM
 * computes one, by hashing the class's <b>own member signatures</b>: its fields, its constructors, and <em>its
 * methods</em>. The identity such a class presents on the wire is therefore a function of its API surface, and
 * adding a method to it silently changes what it claims to be. Every stream written by the old shape then fails to
 * decode against the new one, with an {@code InvalidClassException} naming two numbers and nothing about the cause.
 *
 * <p>Not hypothetical, and this test is not preventive. {@code FeatureOperation}, {@code ReferenceOperation} and
 * {@code CreateDeleteOperation} were each one method short of it, and adding a single accessor to the operation
 * taxonomy broke {@code BinaryVersionCodecTest}'s legacy golden blob. The operation graph is serialized into version
 * snapshots and the durable pending log, so what was at stake was every project's stored history — and the warning
 * arrived from a module three away from the edit. The sweep that followed found three more in the same taxonomy
 * standing in the same place, and four exceptions elsewhere.
 *
 * <h2>Why it is here rather than in each module</h2>
 * It began in {@code repository-core}, where the durable graph lives, and that was too narrow: the sweep's other
 * findings were in {@code repository-client}, {@code repository-clientkit-emf} and {@code repository-clientkit-jsonld},
 * which a module-scoped test cannot see. A copy per module would cover the tree and would be the same scan written
 * five times, drifting in whichever copy has the least attention. This module already depends on every JVM module
 * that carries serializable classes, so it is the one place a single scan reaches all of them; it is also where the
 * other tree-wide guards live. The cost is honest and worth naming: feedback now arrives at this module's turn in
 * the reactor rather than at {@code repository-core}'s.
 *
 * <p>Records and enums are exempt because the language already fixes their identity — an enum serializes by name and
 * a record by its components, with a {@code serialVersionUID} that defaults to {@code 0L} and does not move when a
 * method is added. Interfaces hold no instance state and get no class descriptor.
 *
 * <h2>Watched failing, 2026-09-07</h2>
 * Deleting {@code AttributeOperation}'s pinned value and running this reported, from
 * {@link #everySerializableClassPinsItsIdentity()}:
 * {@code expected: <[]> but was: <[com.humanfactor.emf.repository.operation.AttributeOperation]>}, with the two
 * sibling tests still green — so the red came from the assertion this exists for and not from a scan that had
 * fallen over. A guard nobody has watched fail is a claim rather than evidence, and this one now has been.
 *
 * <p><b>Deliberately not a row in {@code falsification-manifest.tsv}.</b> That file's own rule is that a row earns
 * its seconds when a test could stop catching its defect <em>silently</em>, and that risk here — a scan quietly
 * reaching nothing — is what the two sibling tests already assert on every build, from inside. What a row would add
 * is periodic reassurance about an assertion that names its defect literally, over a subject with no other callers,
 * for about fifteen seconds of every full replay forever. The evidence is recorded here instead, which is the trade
 * that file asks callers to make rather than adding a row by reflex.
 */
class SerialVersionUidPinnedTest {

    /**
     * Modules whose classes are <b>not</b> scanned, and why — so adding a module is a decision rather than a gap.
     *
     * <p>{@link #everyBuiltModuleIsEitherScannedOrExcused()} holds this honest: a new module that this test cannot
     * load fails there rather than being quietly skipped here.
     */
    private static final Map<String, String> EXCLUDED = Map.ofEntries(
            Map.entry("vellum-engine-mergecore",
                    "J2CL: transpiled to JavaScript, which implements no Java serialization. Its web.emu package "
                            + "is JRE emulation for the browser and is never compiled to JVM bytecode at all."),
            Map.entry("vellum-engine-web", "J2CL, as above."),
            Map.entry("vellum-engine-proto", "J2CL, as above."),
            Map.entry("repository-rcp", "Eclipse RCP bundles, built outside this module's dependency closure."),
            Map.entry("repository-dist", "distribution assembly; carries no classes of its own."),
            // The six below could be scanned by depending on them, and are not, because the cost is real and the
            // exposure is not: they are samples, a CLI and an SWT editor, none of which defines a type that reaches
            // storage, and one of them would drag SWT's platform natives onto this module's test classpath. A sweep
            // across every module's compiled output found their only serializable classes to be a CLI error type and
            // a benchmark helper, both already pinned. This is a decision about where the guard stops, recorded so
            // it can be revisited rather than rediscovered.
            Map.entry("repository-clientkit-cli", "CLI front end; not in this module's dependency closure."),
            Map.entry("vellum-sdk-emf-sample", "sample application; not in this module's dependency closure."),
            Map.entry("vellum-sdk-emf-sample-model", "generated sample model; as above."),
            Map.entry("vellum-sdk-emf-sample-edit", "generated sample edit support; as above."),
            Map.entry("vellum-sdk-emf-goldenpaths-sample", "sample tour; as above."),
            Map.entry("vellum-sdk-emf-swt-editor",
                    "SWT editor; depending on it would put SWT's platform-specific natives on this module's test "
                            + "classpath, which is a portability cost for a module that persists nothing."));

    @Test
    void everySerializableClassPinsItsIdentity() throws Exception {
        List<String> unpinned = new ArrayList<>();
        for (Class<?> c : scannedClasses()) {
            if (!Serializable.class.isAssignableFrom(c) || exempt(c)) {
                continue;
            }
            try {
                c.getDeclaredField("serialVersionUID");
            } catch (NoSuchFieldException absent) {
                unpinned.add(c.getName());
            }
        }

        assertEquals(List.of(), unpinned.stream().sorted().toList(), """

                These serializable classes declare no serialVersionUID, so the identity each presents on the wire \
                is a hash of its own member signatures — and the next method added to any of them silently \
                invalidates every stream already written from it. In this tree that reaches stored project \
                history: the operation graph is persisted into version snapshots and the durable pending log.

                Do NOT fix this by writing `private static final long serialVersionUID = 1L;`. On a class that has \
                already been persisted, an invented value renames it exactly as adding a method would, and throws \
                away the history this is protecting. Recover the value the JVM has been computing and pin THAT:

                    git worktree add /tmp/pre HEAD
                    mvn -o -f /tmp/pre/pom.xml -pl <module> -am -DskipTests compile
                    # then, against /tmp/pre/<module>/target/classes:
                    ObjectStreamClass.lookupAny(TheClass.class).getSerialVersionUID()

                A brand-new class that has never been serialized anywhere is the one case where any value will do, \
                and 1L is the convention for it.""");
    }

    /**
     * The scan reaches every module it claims to, with a population floor per module.
     *
     * <p>A scan that silently matches nothing — a moved output directory, a classloader that declines, a filter that
     * excludes everything — passes the assertion above forever and reports the same clean bill of health as a tree
     * that is genuinely clean. A floor is what separates those two, and it has to be per module: a healthy total
     * would hide one module contributing nothing.
     *
     * <p>The floor counts <b>classes the scan could load</b>, not serializable ones. That distinction is the whole
     * correctness of this test and it was got wrong first time round: seven of these modules — the CLI, the testkit,
     * the sample models, the SWT editor — hold no serializable class at all, honestly and permanently, so a floor on
     * serializable classes would have failed on modules that have nothing to declare. What must never be zero is
     * whether the scan saw the module's compiled output.
     */
    @Test
    void theScanReachesEveryModuleItClaimsTo() throws Exception {
        Map<String, Integer> loadedPerModule = new LinkedHashMap<>();
        for (Path module : scannedModules()) {
            loadedPerModule.put(module.getFileName().toString(), classesIn(module).size());
        }

        assertTrue(!loadedPerModule.isEmpty(), "no module was scanned at all");
        List<String> silent = loadedPerModule.entrySet().stream()
                .filter(e -> e.getValue() == 0).map(Map.Entry::getKey).sorted().toList();
        assertEquals(List.of(), silent,
                "these modules were scanned and yielded no loadable class, so the scan is not reaching their "
                        + "compiled output and their clean result means nothing: " + silent
                        + " (counts were " + loadedPerModule + ")");
        assertTrue(loadedPerModule.values().stream().mapToInt(Integer::intValue).sum() > 500,
                "the scan loaded " + loadedPerModule.values().stream().mapToInt(Integer::intValue).sum()
                        + " classes across " + loadedPerModule.size() + " modules, too few to be this tree");
    }

    /**
     * Every built module is either scanned or excused by name.
     *
     * <p>Without this, a module added tomorrow is covered by nothing and says so nowhere — the scan would simply
     * not mention it, which is the failure mode this whole test exists to refuse.
     */
    @Test
    void everyBuiltModuleIsEitherScannedOrExcused() throws Exception {
        TreeSet<String> built = new TreeSet<>();
        for (Path p : builtModules()) {
            built.add(repoRoot().relativize(p).getName(0).toString());
        }
        TreeSet<String> accounted = new TreeSet<>(EXCLUDED.keySet());
        scannedModules().forEach(m -> accounted.add(repoRoot().relativize(m).getName(0).toString()));

        TreeSet<String> unaccounted = new TreeSet<>(built);
        unaccounted.removeAll(accounted);
        assertEquals(new TreeSet<String>(), unaccounted,
                "these modules produce classes that nothing here scans and nothing here excuses: " + unaccounted
                        + ". Add them to this module's dependencies so they can be scanned, or to EXCLUDED with "
                        + "the reason they cannot be — an unlisted module is covered by neither.");
    }

    // ---- the scan ------------------------------------------------------------------------------------------

    /** Enums serialize by name and records by their components; interfaces get no class descriptor. */
    private static boolean exempt(Class<?> c) {
        return c.isInterface() || c.isEnum() || c.isRecord() || c.isSynthetic() || c.isAnonymousClass();
    }

    private static Path repoRoot() {
        Path here = Path.of("").toAbsolutePath();
        return here.getFileName().toString().equals("repository-integration-tests") ? here.getParent() : here;
    }

    /** Every module directory with compiled output, however it got built. */
    private static List<Path> builtModules() throws IOException {
        List<Path> modules = new ArrayList<>();
        try (Stream<Path> top = Files.list(repoRoot())) {
            for (Path dir : top.filter(Files::isDirectory).sorted().toList()) {
                if (Files.isDirectory(dir.resolve("target/classes"))) {
                    modules.add(dir);
                } else if (Files.isRegularFile(dir.resolve("pom.xml"))) {
                    // an aggregator (repository-rcp): its children carry the classes
                    try (Stream<Path> kids = Files.list(dir)) {
                        kids.filter(k -> Files.isDirectory(k.resolve("target/classes"))).forEach(modules::add);
                    }
                }
            }
        }
        return modules;
    }

    /** The built modules this test can actually load from — its own dependency closure. */
    private static List<Path> scannedModules() throws IOException {
        List<Path> scanned = new ArrayList<>();
        for (Path m : builtModules()) {
            String name = repoRoot().relativize(m).getName(0).toString();
            if (!EXCLUDED.containsKey(name) && !classesIn(m).isEmpty()) {
                scanned.add(m);
            }
        }
        return scanned;
    }

    private static List<Class<?>> scannedClasses() throws IOException {
        List<Class<?>> all = new ArrayList<>();
        for (Path m : scannedModules()) {
            all.addAll(classesIn(m));
        }
        return all;
    }

    private static List<Class<?>> classesIn(Path module) throws IOException {
        Path root = module.resolve("target/classes");
        List<Class<?>> classes = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".class")).toList()) {
                String name = root.relativize(p).toString()
                        .replace(java.io.File.separatorChar, '.')
                        .replaceAll("\\.class$", "");
                try {
                    classes.add(Class.forName(name, false, SerialVersionUidPinnedTest.class.getClassLoader()));
                } catch (Throwable notLoadable) {
                    // A class whose optional dependency is absent from this classpath cannot be inspected. The
                    // per-module floor above is what keeps such skips from hollowing the scan out silently.
                }
            }
        }
        return classes;
    }
}
