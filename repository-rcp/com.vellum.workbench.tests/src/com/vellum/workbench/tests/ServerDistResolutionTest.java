package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.clientkit.server.LocalServerException;
import com.vellum.workbench.app.ChildProcessServerLauncher;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Unit coverage for {@link ChildProcessServerLauncher#classpathForConfiguredDist} — how the launcher turns a
 * {@code -Dvellum.server.dist} / {@code VELLUM_SERVER_DIST} value into a child-JVM classpath. Pure filesystem logic
 * over temp directories (no workbench, no child process), so it runs alongside the SWTBot suite cheaply.
 *
 * <p>The recovery cases pin the fix for the reported "Could not start Local Vellum … target/classes is empty or
 * missing the server jar" failure: pointing the dist one directory off — at {@code repository-server/target} or
 * {@code .../target/classes} instead of the assembled {@code .../target/server-dist} — now resolves to the real
 * {@code server-dist} instead of failing.
 */
public final class ServerDistResolutionTest {

    private Path root;

    @Before
    public void setUp() throws IOException {
        root = Files.createTempDirectory("vellum-server-dist-test");
    }

    @After
    public void tearDown() throws IOException {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> tree = Files.walk(root)) {
            tree.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // best-effort temp cleanup
                }
            });
        }
    }

    /** A directory that actually carries the server jar resolves to its {@code dir/*} glob, verbatim. */
    @Test
    public void aPopulatedDistResolvesToItsGlob() throws IOException {
        Path dist = seededServerDist(root.resolve("target").resolve("server-dist"));

        String classpath = ChildProcessServerLauncher.classpathForConfiguredDist(dist.toString());

        assertEquals(dist.toAbsolutePath() + File.separator + "*", classpath);
    }

    /** A non-directory value is a literal classpath the caller supplied — trusted verbatim, never validated. */
    @Test
    public void aLiteralClasspathIsTrustedVerbatim() {
        String literal = "/opt/vellum/a.jar" + File.pathSeparator + "/opt/vellum/b.jar";

        assertEquals(literal, ChildProcessServerLauncher.classpathForConfiguredDist(literal));
    }

    /** The reported misconfiguration: pointed at {@code target/classes}; recovers to the sibling {@code server-dist}. */
    @Test
    public void pointingAtTargetClassesRecoversToTheSiblingServerDist() throws IOException {
        Path target = Files.createDirectories(root.resolve("target"));
        Path classes = Files.createDirectories(target.resolve("classes"));
        Path dist = seededServerDist(target.resolve("server-dist"));

        String classpath = ChildProcessServerLauncher.classpathForConfiguredDist(classes.toString());

        assertEquals(dist.toAbsolutePath() + File.separator + "*", classpath);
    }

    /** Pointed at {@code target} itself (the module build dir): recovers to the child {@code server-dist}. */
    @Test
    public void pointingAtTargetRecoversToTheChildServerDist() throws IOException {
        Path target = Files.createDirectories(root.resolve("target"));
        Path dist = seededServerDist(target.resolve("server-dist"));

        String classpath = ChildProcessServerLauncher.classpathForConfiguredDist(target.toString());

        assertEquals(dist.toAbsolutePath() + File.separator + "*", classpath);
    }

    /** No jar and no recoverable {@code server-dist} nearby: an actionable failure that names the real directory. */
    @Test
    public void anUnrecoverableDirectoryFailsWithActionableGuidance() throws IOException {
        Path classes = Files.createDirectories(root.resolve("target").resolve("classes"));

        LocalServerException failure = assertThrows(LocalServerException.class,
                () -> ChildProcessServerLauncher.classpathForConfiguredDist(classes.toString()));

        assertTrue("names the empty/missing dist directory: " + failure.getMessage(),
                failure.getMessage().contains(classes.toAbsolutePath().toString()));
        assertTrue("points the user at server-dist: " + failure.getMessage(),
                failure.getMessage().contains("server-dist"));
    }

    /** Creates {@code dir} and drops a plausible {@code repository-server-*.jar} into it, returning the directory. */
    private static Path seededServerDist(Path dir) throws IOException {
        Files.createDirectories(dir);
        Files.write(dir.resolve("repository-server-0.1.0-SNAPSHOT.jar"), new byte[] {'P', 'K', 3, 4});
        return dir;
    }
}
