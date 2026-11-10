package com.humanfactor.emf.repository.it.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.buildscan.ClassFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * <b>A compiled class that names an auxiliary class of its own must have that class file beside it.</b>
 * Outer present, {@code Outer$1} missing, is a compiled tree that throws {@code NoClassDefFoundError} at the
 * first test that touches it — and nothing in this build said so until the JVM did.
 *
 * <h2>This is the inverse of the ghost, and the inverse is the half that kept happening</h2>
 * {@code NoCompiledClassOutlivesItsSourceTest} catches a {@code .class} whose {@code .java} has gone. Its own
 * note records what it cannot catch: *"a source whose classes are missing — which is the shape the 24
 * {@code NoClassDefFound} errors took from the compiler's side"*, and concludes *"'every source has its
 * classes' has no clean form"*.
 *
 * <p>That conclusion was right about <em>sources</em> and wrong about the question. An abstract class
 * legitimately produces no {@code $1}, so nothing can be derived from a {@code .java}. But a <b>compiled
 * class says what its own auxiliaries are</b>: javac writes them into the {@code InnerClasses} attribute, and
 * that is the same list the JVM resolves against. Asking the bytecode instead of the source turns a question
 * with no clean form into an equality.
 *
 * <p><b>Three incidents.</b> 24 × {@code …ConformanceTest$1}; then, in one build,
 * {@code SpecNamesTest$1Listed} and 23 × {@code ControllerSyncGatewayConformanceTest$1}. All three were a
 * partial output directory, all three in {@code target/test-classes}, and all three looked like a defect in
 * the named test.
 *
 * <h2>Why the two misses are different kinds, which decided how this reads the class</h2>
 * The first attempt used {@code CallGraph}'s call owners, because an anonymous class is instantiated and so
 * appears as the owner of an {@code invokespecial}. It found {@code SpecNamesTest$1Listed} — a local record,
 * which is constructed — and <b>missed</b> {@code ControllerSyncGatewayConformanceTest$1}, which is javac's
 * synthetic switch-map for a {@code switch} over an enum: the outer only reads a static field from it, so it
 * is a {@code getstatic} and not a call at all. A calls-based scan sees some auxiliaries and not others, which
 * is worse than seeing none, because it reports clean on the cases it cannot see. {@link ClassFile#innerClasses}
 * was added for this and is complete.
 *
 * <h2>Why it reads test output too, which the ghost guard does not</h2>
 * All three incidents were in {@code target/test-classes}. A guard over {@code target/classes} alone would
 * have caught none of them.
 *
 * <h2>Why the state persists, which is the part that makes a guard worth its seconds</h2>
 * Measured rather than assumed. {@code maven-compiler-plugin}'s staleness check maps {@code Foo.java} to
 * {@code Foo.class} — <b>the outer only</b>. A missing {@code Foo$1.class} therefore does not make
 * {@code Foo.java} stale, so an incremental build prints *"Nothing to compile - all classes are up to date"*
 * and leaves it missing. The failure survives every subsequent {@code mvn test} and {@code mvn install} until
 * something forces a full recompile — a changed dependency does, which is why this can appear to fix itself
 * and then come back.
 *
 * <p><b>That same mechanism defeats the obvious falsification</b>, and it is recorded because it cost a
 * confident wrong result: deleting an auxiliary class file and running {@code mvn test} showed this guard
 * GREEN, because the run before it had changed {@code repository-buildscan} and the full recompile restored
 * the file before the scan read it. A falsification of this guard has to bypass compilation
 * ({@code mvn surefire:test}) or it is testing the build rather than the check.
 */
class EveryCompiledClassHasTheAuxiliariesItNamesTest {

    /**
     * A floor on the walk, because a scan that reaches nothing finds nothing missing.
     *
     * <p>Far below the real figure (3,299 at the commit that added this), and guarding a zero rather than a
     * number — the probe that preceded {@code NoCompiledClassOutlivesItsSourceTest} reported a clean tree
     * across 35 modules after reading no files at all, and the only thing that would have caught it was a
     * count of the thing being graded.
     */
    private static final int FEWEST_PLAUSIBLE_CLASS_FILES = 1500;

    /**
     * And a floor on the <b>auxiliary references examined</b>, which is the one that matters here.
     *
     * <p>The other floor counts files opened. This counts the thing actually being checked: if
     * {@code innerClasses} came back empty for every class — a parser that silently stopped recognising the
     * attribute — every file would still be walked, the floor above would pass, and this guard would report a
     * clean tree having compared nothing. That is the same vacuous pass one level in, and it is the shape this
     * package keeps relearning. The real figure is 1,078 auxiliary references over those 3,299 files — about
     * one class in three has one — and both numbers were read out of this guard's own floor messages rather
     * than from a separate probe, which is the cheapest honest way to learn them.
     */
    private static final int FEWEST_PLAUSIBLE_AUXILIARIES = 400;

    /** And a floor on the output directories, which catches a glob that matched one module instead of the tree. */
    private static final int FEWEST_PLAUSIBLE_OUTPUT_DIRS = 20;

    @Test
    void everyClassThatNamesAnAuxiliaryOfItsOwnHasThatClassFileBesideIt() throws IOException {
        List<Path> outputs = compiledOutputDirectories();
        assertTrue(outputs.size() >= FEWEST_PLAUSIBLE_OUTPUT_DIRS,
                "found only " + outputs.size() + " compiled output directories, under the floor of "
                        + FEWEST_PLAUSIBLE_OUTPUT_DIRS + "; the glob is wrong and a short list makes this check "
                        + "pass by looking at almost nothing");

        int walked = 0;
        int auxiliaries = 0;
        TreeMap<String, TreeSet<String>> missing = new TreeMap<>();
        for (Path output : outputs) {
            try (Stream<Path> tree = Files.walk(output)) {
                for (Path file : tree.filter(p -> p.getFileName().toString().endsWith(".class")).toList()) {
                    ClassFile read = ClassFile.read(file);
                    walked++;
                    if (read == null) {
                        continue;
                    }
                    for (String inner : read.innerClasses) {
                        if (!inner.startsWith(read.name + "$")) {
                            // A nested type this class merely refers to — java.util.Map$Entry and the like.
                            // Only an auxiliary of THIS class is one this output directory owes.
                            continue;
                        }
                        auxiliaries++;
                        if (!Files.exists(output.resolve(inner + ".class"))) {
                            missing.computeIfAbsent(relative(output), o -> new TreeSet<>()).add(inner);
                        }
                    }
                }
            }
        }

        assertTrue(walked >= FEWEST_PLAUSIBLE_CLASS_FILES,
                "read only " + walked + " class files, under the floor of " + FEWEST_PLAUSIBLE_CLASS_FILES
                        + ". The walk is not reaching the compiled output, and a walk that reads nothing has "
                        + "nothing missing in it");
        assertTrue(auxiliaries >= FEWEST_PLAUSIBLE_AUXILIARIES,
                "read " + walked + " class files and found only " + auxiliaries + " auxiliary reference(s), "
                        + "under the floor of " + FEWEST_PLAUSIBLE_AUXILIARIES + ". The files were opened and "
                        + "the InnerClasses attribute yielded nothing, so this check compared nothing and is "
                        + "about to report a clean tree");

        assertEquals(new TreeMap<>(), missing,
                "these compiled classes name an auxiliary class of their own that is NOT on disk beside them. "
                        + "A JVM resolving one throws NoClassDefFoundError, and it throws it against the test "
                        + "that happened to touch it first, so the failure names the wrong thing: an anonymous "
                        + "class, a local class or record, or javac's synthetic switch-map for a switch over an "
                        + "enum. The compiled output is PARTIAL, not wrong — `mvn install` does NOT repair it "
                        + "because the outer class is present and up to date. Only a clean build does:\n"
                        + "  mvn -B -ntp clean install -DskipTests\n"
                        + "  mvn -B -ntp -DskipTests -Ptycho -f repository-rcp/pom.xml clean verify\n"
                        + "(the second line is the workbench, which is Tycho-only and whose output a plain "
                        + "clean does not reach). Missing auxiliaries, by output directory:\n  " + missing);
    }

    // -------------------------------------------------------------------------------------------------------------

    /**
     * Every {@code target/classes} and {@code target/test-classes} in the tree, at the two depths it uses.
     *
     * <p>Globbed rather than read from the reactor for the reason
     * {@code NoCompiledClassOutlivesItsSourceTest} records: {@code SerializableScan.allDeclaredModules}
     * excludes anything declared inside a {@code <profile>}, which is every Tycho bundle.
     */
    private static List<Path> compiledOutputDirectories() throws IOException {
        Path root = repoRoot();
        TreeSet<Path> outputs = new TreeSet<>();
        // Depth 3 reaches `<module>/target/classes`, depth 4 `repository-rcp/<bundle>/target/classes`.
        try (Stream<Path> tree = Files.walk(root, 4)) {
            tree.filter(Files::isDirectory)
                    .filter(p -> {
                        String name = p.getFileName().toString();
                        return name.equals("classes") || name.equals("test-classes");
                    })
                    .filter(p -> p.getParent() != null && p.getParent().getFileName().toString().equals("target"))
                    .forEach(outputs::add);
        }
        return new ArrayList<>(outputs);
    }

    private static String relative(Path output) {
        return repoRoot().relativize(output).toString().replace('\\', '/');
    }

    private static Path repoRoot() {
        Path here = Path.of("").toAbsolutePath();
        return here.getFileName().toString().equals("repository-integration-tests") ? here.getParent() : here;
    }
}
