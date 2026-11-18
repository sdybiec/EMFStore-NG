package com.vellum.workbench.scans;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.buildscan.CompiledOutput;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * <b>The Tycho bundles' compiled output is real and complete</b>: no class whose source is gone, and no class
 * missing an auxiliary class it names as its own.
 *
 * <p>These are {@code NoCompiledClassOutlivesItsSourceTest} and {@code EveryCompiledClassHasTheAuxiliariesItNamesTest}
 * from {@code repository-integration-tests}, over the modules those two now leave out. Both used to glob the whole
 * tree, the Tycho bundles included, from the default build, which does not compile a single bundle: after a pull
 * that moved a workbench class, a plain {@code mvn clean install} refused over a ghost the last Tycho build had
 * left, and nothing it could do would remove it. The checks are one implementation, in {@link CompiledOutput}, and
 * each build now runs it over the output that build produces.
 *
 * <p>A ghost here is not a curiosity. The one that established the ghost guard was in {@code com.vellum.workbench.ui}:
 * {@code DisplayThreadTransportCallsTest} found two {@code MergeWizard}s and reported the moved one as a defect.
 * Both scans run in this module, so this one is what makes the other's answer about the tree.
 */
class WorkbenchOutputIsCompleteTest {

    /**
     * Floors against a walk that reached nothing, which reports every module as clean. Far below the real figures,
     * which were 15 modules, 456 class files and 137 auxiliary references at the commit that added this: the
     * floors guard a zero, not a number.
     */
    private static final int FEWEST_PLAUSIBLE_MODULES = 8;
    private static final int FEWEST_PLAUSIBLE_CLASS_FILES = 200;
    private static final int FEWEST_PLAUSIBLE_AUXILIARIES = 40;

    @Test
    void everyWorkbenchClassStillHasTheSourceItWasCompiledFrom() throws IOException {
        List<Path> modules = compiled();
        assertTrue(modules.size() >= FEWEST_PLAUSIBLE_MODULES,
                "only " + modules.size() + " Tycho modules have compiled output, under the floor of "
                        + FEWEST_PLAUSIBLE_MODULES + "; this module runs at the end of the Tycho build, after them");

        CompiledOutput.Ghosts found = CompiledOutput.ghosts(modules);
        assertTrue(found.classFiles() >= FEWEST_PLAUSIBLE_CLASS_FILES,
                "walked only " + found.classFiles() + " class files, under the floor of "
                        + FEWEST_PLAUSIBLE_CLASS_FILES + "; an empty walk reports every bundle as clean");

        TreeMap<String, SortedSet<String>> ghosts = byRelative(found.byModule());
        assertEquals(new TreeMap<>(), ghosts,
                "these bundles hold compiled classes whose source is gone — ghosts from a move or a delete, which "
                        + "every scan in this module would grade as real code. An incremental Tycho build does NOT "
                        + "remove them; a clean one does:\n"
                        + "  mvn -B -ntp -Ptycho -f repository-rcp/pom.xml clean verify\n"
                        + "Ghost classes, by bundle:\n  " + ghosts);
    }

    @Test
    void everyWorkbenchClassThatNamesAnAuxiliaryOfItsOwnHasThatClassFileBesideIt() throws IOException {
        List<Path> outputs = new ArrayList<>();
        for (Path module : compiled()) {
            outputs.add(module.resolve("target").resolve("classes"));
            Path tests = module.resolve("target").resolve("test-classes");
            if (Files.isDirectory(tests)) {
                outputs.add(tests);
            }
        }

        CompiledOutput.MissingAuxiliaries found = CompiledOutput.missingAuxiliaries(outputs);
        assertTrue(found.classFiles() >= FEWEST_PLAUSIBLE_CLASS_FILES,
                "read only " + found.classFiles() + " class files, under the floor of "
                        + FEWEST_PLAUSIBLE_CLASS_FILES);
        assertTrue(found.auxiliaries() >= FEWEST_PLAUSIBLE_AUXILIARIES,
                "read " + found.classFiles() + " class files and found only " + found.auxiliaries()
                        + " auxiliary reference(s), under the floor of " + FEWEST_PLAUSIBLE_AUXILIARIES
                        + "; the InnerClasses attribute yielded nothing, so this compared nothing");

        TreeMap<String, SortedSet<String>> missing = byRelative(found.byOutput());
        assertEquals(new TreeMap<>(), missing,
                "these compiled classes name an auxiliary class of their own that is NOT on disk beside them, and "
                        + "the first test that touches one throws NoClassDefFoundError naming the wrong thing. The "
                        + "output is partial; an incremental build does not repair it because the outer class is "
                        + "up to date. A clean one does:\n"
                        + "  mvn -B -ntp -Ptycho -f repository-rcp/pom.xml clean verify\n"
                        + "Missing auxiliaries, by output directory:\n  " + missing);
    }

    /** The Tycho modules with compiled output, test bundles included: their classes are graded like any other. */
    private static List<Path> compiled() throws IOException {
        return WorkbenchScans.tychoModules().stream()
                .filter(module -> Files.isDirectory(module.resolve("target").resolve("classes")))
                .collect(Collectors.toList());
    }

    private static TreeMap<String, SortedSet<String>> byRelative(java.util.Map<Path, SortedSet<String>> found) {
        Path root = WorkbenchScans.repoRoot();
        TreeMap<String, SortedSet<String>> out = new TreeMap<>();
        found.forEach((path, names) -> out.put(root.relativize(path).toString().replace('\\', '/'), names));
        return out;
    }
}
