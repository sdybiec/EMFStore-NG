package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards {@code .mvn/jvm.config}, which every Maven invocation in this repository reads.
 *
 * <p><b>Why the file exists.</b> j2cl transpiles inside the Maven JVM, and its javac frontend reaches into
 * {@code jdk.compiler} internals. j2cl-tasks ships {@code ModuleAccess.ensureJdkCompilerAccess()} to open those
 * packages at runtime via Unsafe — but its only caller is {@code GwtIncompatiblePreprocessor}, which only
 * {@code StripSourcesTask} uses. So the exports get opened as a <em>side effect</em> of the
 * {@code stripped_sources} task running. Serve that task from the disk cache while {@code transpiled_js} still
 * has to run, and nothing opens the module:
 *
 * <pre>
 * java.lang.IllegalAccessError: class com.google.j2cl.transpiler.frontend.javac.JavacParser
 * cannot access class com.sun.tools.javac.util.Context (in module jdk.compiler)
 * </pre>
 *
 * <p>That reads as an intermittent compiler fault from the outside, because it tracks cache state rather than
 * anything in the sources. Granting the exports up front removes the dependency on task ordering.
 *
 * <p><b>Why it needs a test.</b> The obvious way to record all of the above is a comment at the top of the file
 * — and that breaks every {@code mvn} command in the repository. The launcher reads {@code jvm.config} through
 * {@code concat_lines} and passes every token straight to the JVM; this Maven does not strip {@code #} lines, so
 * a comment becomes an argument and even {@code mvn -v} dies with {@code Could not find or load main class #}.
 * The damage is total and the cause is invisible, so the prose lives in this javadoc and the file stays flags-only.
 */
class JvmConfigTest {

    /**
     * {@code ModuleAccess.JDK_COMPILER_PACKAGES}, read out of the shipped class. Kept as a literal because the
     * jar is a build-plugin dependency and is not on any module's classpath — a drift guard that has to resolve
     * an artifact by hand is a worse trade than a list that fails loudly when j2cl adds a package.
     */
    private static final Set<String> REQUIRED_PACKAGES = Set.of(
            "api", "code", "comp", "file", "main", "model", "parser", "processing", "tree", "util");

    private static List<String> lines() {
        Path config = repoRoot().resolve(".mvn/jvm.config");
        assertTrue(Files.isRegularFile(config), ".mvn/jvm.config is missing; the j2cl transpile needs it");
        try {
            return Files.readAllLines(config, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + config, e);
        }
    }

    /**
     * No comments, no blank lines, nothing the launcher would hand the JVM as a main class.
     *
     * <p><b>This assertion cannot catch a {@code #} comment when run under Maven, and that is fine.</b> Such a
     * line kills the launcher outright — {@code Could not find or load main class #} — so the build dies before
     * surefire starts and this test never executes. Verified by injecting one. The case that motivated the rule
     * is therefore self-enforcing and immediate, which is the best possible failure mode; what remains for this
     * assertion is the quieter variant, a non-flag token the JVM happens to tolerate, plus stating the constraint
     * where someone about to add a comment will read it.
     */
    @Test void everyLineIsAJvmFlag() {
        List<String> offenders = lines().stream()
                .filter(line -> !line.startsWith("-"))
                .collect(Collectors.toList());
        assertTrue(offenders.isEmpty(),
                ".mvn/jvm.config lines are passed verbatim to the JVM, so each must be a flag. "
                        + "Comments and blank lines break every mvn invocation. Offending: " + offenders);
    }

    @Test void grantsEveryJdkCompilerExportJ2clNeeds() {
        Set<String> exported = lines().stream()
                .filter(line -> line.startsWith("--add-exports=jdk.compiler/com.sun.tools.javac."))
                .map(line -> line.substring("--add-exports=jdk.compiler/com.sun.tools.javac.".length()))
                .map(rest -> rest.substring(0, rest.indexOf('=')))
                .collect(Collectors.toSet());
        assertEquals(REQUIRED_PACKAGES, exported,
                "the j2cl javac frontend needs exactly ModuleAccess.JDK_COMPILER_PACKAGES opened; "
                        + "a missing one surfaces as IllegalAccessError only when stripped_sources is cache-served");
    }

    @Test void everyExportTargetsTheUnnamedModule() {
        // The plugin loads j2cl into the unnamed module; exporting anywhere else is a silent no-op.
        List<String> offenders = lines().stream()
                .filter(line -> !line.endsWith("=ALL-UNNAMED"))
                .collect(Collectors.toList());
        assertTrue(offenders.isEmpty(),
                "j2cl runs in the unnamed module, so each export must target ALL-UNNAMED. Offending: " + offenders);
    }

    private static Path repoRoot() {
        try {
            // …/repository-integration-tests/target/test-classes → the repo root is three parents up.
            Path testClasses = Path.of(
                    JvmConfigTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return testClasses.getParent().getParent().getParent();
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException("cannot locate the test-classes directory", e);
        }
    }
}
