package com.vellum.workbench.scans;

import com.humanfactor.emf.repository.buildscan.CompiledOutput;
import com.humanfactor.emf.repository.buildscan.ReactorModules;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/**
 * What every scan in this module shares: where the repository is, where its checked-in inventories are, which
 * modules are the workbench, and the two freshness refusals that come before any of them grades anything.
 *
 * <h2>Why these scans live here, at the end of the Tycho build</h2>
 * They read the workbench's compiled output, and the workbench builds only under {@code -Ptycho}. They used to
 * live in {@code repository-integration-tests}, in the default reactor, which compiles none of it: a plain
 * {@code mvn clean install} reached them with whatever the last Tycho build had left behind. On any checkout where
 * a workbench source had moved since, they refused, correctly, and the default build failed over output it does
 * not produce. Using the build meant knowing the order of two others. Here the bundles they read are compiled
 * earlier in the same reactor, so the order is the build's, not the developer's.
 */
final class WorkbenchScans {

    /** How to make every input these scans read current. */
    static final String REBUILD = "  mvn -B -ntp install -DskipTests          (the client tiers the graph reads)\n"
            + "  mvn -B -ntp -Ptycho -f repository-rcp/pom.xml verify   (the workbench, which this module "
            + "runs at the end of)";

    private WorkbenchScans() {
    }

    /** The repository root: the nearest directory up from here with a {@code repository-rcp} module beside a POM. */
    static Path repoRoot() {
        Path here = Path.of("").toAbsolutePath();
        for (Path dir = here; dir != null; dir = dir.getParent()) {
            if (Files.isRegularFile(dir.resolve("pom.xml"))
                    && Files.isRegularFile(dir.resolve("repository-rcp").resolve("pom.xml"))) {
                return dir;
            }
        }
        throw new IllegalStateException("no repository root above " + here);
    }

    /** One of this module's checked-in inventories. */
    static Path resource(String name) {
        return repoRoot().resolve("repository-rcp").resolve("workbench-scan-tests").resolve("src").resolve("test")
                .resolve("resources").resolve(name);
    }

    /** The modules the default build declares, transitively: the client tiers the workbench is built on. */
    static List<Path> defaultReactor() throws IOException {
        return ReactorModules.declared(repoRoot());
    }

    /** The Tycho modules: every module {@code repository-rcp} lists inside its {@code tycho} profile. */
    static List<Path> tychoModules() throws IOException {
        return ReactorModules.declaredInProfiles(repoRoot().resolve("repository-rcp"));
    }

    /**
     * Refuse before grading anything when the scan library or any of {@code modules} is older than its sources.
     *
     * <p>The library check exists because of where this module sits. Built from the repository root, the reactor
     * holds {@code repository-buildscan} and Maven resolves it to that module's fresh output. Built on its own
     * ({@code -f repository-rcp/pom.xml}) it resolves the library from the local repository, so an edit to the call
     * graph that was never installed would be graded by the previous one, and pass. That is the skew
     * {@code workbench-sdk-jars}' guard refuses for the bundles' own dependencies; it is checked here rather than
     * added to that list because that list is the jars the workbench is built on, and this library is not one.
     */
    static void requireFresh(List<Path> modules) throws IOException {
        Path root = repoRoot();
        Path library;
        try {
            library = Path.of(CompiledOutput.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException unreadable) {
            throw new IOException("cannot locate the scan library", unreadable);
        }
        Path sources = root.resolve("repository-buildscan").resolve("src").resolve("main");
        long newestSource = newest(sources);
        long built = Files.isDirectory(library) ? newest(library) : Files.getLastModifiedTime(library).toMillis();
        if (newestSource > built) {
            throw new IllegalStateException("the scan library these checks run on (" + library + ") is OLDER THAN "
                    + "ITS SOURCES in " + root.relativize(sources) + ", so they would grade with code that is not "
                    + "in the tree. Install it and run again:\n  mvn -B -ntp install -DskipTests");
        }
        CompiledOutput.requireFresh(root, modules, REBUILD);
    }

    private static long newest(Path tree) throws IOException {
        if (!Files.isDirectory(tree)) {
            return Long.MIN_VALUE;
        }
        try (Stream<Path> walk = Files.walk(tree)) {
            long newest = Long.MIN_VALUE;
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                newest = Math.max(newest, Files.getLastModifiedTime(file).toMillis());
            }
            return newest;
        }
    }
}
