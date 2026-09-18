package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every {@code emf-regen} profile strips the scaffolding its generator flattens into the source tree.
 *
 * <h2>What goes wrong without it</h2>
 * The EMF code generator does not only emit Java. Alongside it, it writes {@code plugin.xml},
 * {@code plugin.properties}, {@code build.properties}, {@code META-INF/} and {@code icons/} into the output
 * directory — OSGi packaging descriptors that a plain-Maven, JDK-only jar has no use for and that are not checked
 * in. So a regeneration leaves untracked files behind and a dirty working tree, and the next person either commits
 * four files nobody wants or quietly deletes them again.
 *
 * <p>Two of the three {@code emf-regen} profiles in this tree already prune exactly that, with a
 * {@code strip-stray-descriptors-from-src} clean execution bound to the same phase and declared after the
 * generator so it runs second. {@code vellum-sdk-emf-sample-model} did not — <b>the containment sat one directory
 * away for as long as the defect did</b>, which is the recurring shape in this area and the reason this is a check
 * rather than a third copy of the same comment.
 *
 * <h2>Why a guard for three modules</h2>
 * A small population, but one of the three was missing it, and the failure is silent in the way that matters: it
 * shows up as a dirty tree after a manual, opt-in command, which is exactly the kind of thing someone reverts
 * without reading. The rule also stays safe as the population grows — a future generator that emits only Java
 * needs no stripping, and stripping nothing costs nothing.
 */
@Tag("docs")
class EmfRegenStripsItsScaffoldingTest {

    private static final String PROFILE = "<id>emf-regen</id>";
    private static final String STRIP = "<id>strip-stray-descriptors-from-src</id>";

    /** The scaffolding the generator flattens beside the Java, which every stripping fileset must name. */
    private static final List<String> SCAFFOLDING =
            List.of("plugin.xml", "plugin.properties", "build.properties", "META-INF/**");

    @Test
    void everyEmfRegenProfilePrunesTheGeneratorsNonJavaOutput() throws IOException {
        Path repo = repoRoot();
        List<Path> regenPoms = pomsDeclaring(repo, PROFILE);

        // The walk has to find the population before anything is concluded from it: a scan that resolves nothing
        // reports a clean bill over nothing, which is the failure mode this whole family of checks exists to avoid.
        assertTrue(regenPoms.size() >= 3,
                "found " + regenPoms.size() + " POM(s) declaring an emf-regen profile; the scan has drifted, and a "
                        + "check that finds no population proves nothing about it");

        List<String> problems = new ArrayList<>();
        for (Path pom : regenPoms) {
            String text = Files.readString(pom, StandardCharsets.UTF_8);
            String where = RepoPaths.slashed(repo.relativize(pom));
            if (!text.contains(STRIP)) {
                problems.add(where + " declares an emf-regen profile but no " + STRIP + " execution, so a "
                        + "regeneration leaves the generator's OSGi descriptors untracked in the source tree");
                continue;
            }
            for (String scaffold : SCAFFOLDING) {
                if (!text.contains("<include>" + scaffold + "</include>")) {
                    problems.add(where + " strips the generator's scaffolding but does not name " + scaffold);
                }
            }
        }

        assertEquals(List.of(), problems,
                "an emf-regen profile does not prune what its generator writes beside the Java. Add a "
                        + "maven-clean-plugin execution named " + STRIP + ", bound to generate-sources and declared "
                        + "after the codegen plugin so it runs second, listing the scaffolding — see "
                        + "vellum-sdk-emf-sample-edit/pom.xml for the shape: " + problems);
    }

    /** Every {@code pom.xml} in the tree containing {@code marker}, build output aside. */
    private static List<Path> pomsDeclaring(Path repo, String marker) throws IOException {
        try (Stream<Path> paths = Files.walk(repo)) {
            return paths.filter(p -> p.getFileName().toString().equals("pom.xml"))
                    .filter(p -> !RepoPaths.isBuildOutput(p))
                    .filter(p -> {
                        try {
                            return Files.readString(p, StandardCharsets.UTF_8).contains(marker);
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    })
                    .toList();
        }
    }

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("docs/design/README.md"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new UncheckedIOException(new IOException("cannot locate the repository root"));
        }
        return dir;
    }
}
