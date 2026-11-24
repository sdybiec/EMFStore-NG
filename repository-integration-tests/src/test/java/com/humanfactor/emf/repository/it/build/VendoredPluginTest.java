package com.humanfactor.emf.repository.it.build;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The vendored build plugin is the bytes this repository says it is, and it is still wired in.
 *
 * <h2>Why bytes rather than a version number</h2>
 * {@code third-party/m2} holds a jar built from a sibling project whose source is not in this repository, so
 * nothing here can rebuild it and nothing can review a diff of it. A version number would not notice a rebuild
 * under the same {@code -SNAPSHOT}, which is exactly what a snapshot invites: the file changes, the coordinates
 * do not, and every build after that runs a generator nobody chose. The hash is the only description of the
 * artifact this repository can actually hold, so it holds that.
 *
 * <p>This proves identity, not provenance — it says the file is the one that was reviewed, not that the file is
 * good. That is the honest limit of vendoring a binary and it is written down in
 * {@code third-party/m2/README.md} rather than left to be discovered.
 *
 * <h2>Why the wiring is asserted too</h2>
 * The vendored copy is reachable only because {@code .mvn/maven.config} adds it as a local-repository tail. On a
 * developer's machine the plugin is <em>also</em> in {@code ~/.m2}, so deleting that line breaks nothing they can
 * see: the build stays green here and fails on the next clean checkout, which is the failure this whole
 * directory was created to end. A file the build no longer consults is worse than no file — it looks like the
 * problem is handled.
 */
class VendoredPluginTest {

    private static final Path VENDORED = Path.of("..", "third-party", "m2", "com", "humanfactor", "emf");

    /**
     * Recorded with {@code sha256sum} at the time each artifact was vendored; see the README for the refresh
     * procedure, which ends in re-pinning these.
     */
    private static final Map<String, String> EXPECTED = new LinkedHashMap<>(Map.of(
            "emf-codegen-maven-plugin/4.2.3-SNAPSHOT/emf-codegen-maven-plugin-4.2.3-SNAPSHOT.jar",
            "1e56b6ee7e43a4cbbf8004ddf73e868acebfe053a27fda8f463430d7a65c96b4",
            "emf-codegen-maven-plugin/4.2.3-SNAPSHOT/emf-codegen-maven-plugin-4.2.3-SNAPSHOT.pom",
            "b90e4baa3e8da6c84a20dbeacd0cd8c726c50df53624243ee3c4692d4b466b77",
            "emodel-parent/4.2.3-SNAPSHOT/emodel-parent-4.2.3-SNAPSHOT.pom",
            "f5ee35eb127f0d416be5a209e14c2a942bb1a476dba24e4b1e802708b7b05a61"));

    @Test
    void everyVendoredArtifactIsTheOneThatWasReviewed() {
        Map<String, String> actual = new LinkedHashMap<>();
        EXPECTED.forEach((relative, ignored) -> {
            Path file = VENDORED.resolve(relative);
            actual.put(relative, Files.exists(file) ? sha256(file) : "MISSING");
        });

        assertEquals(EXPECTED, actual,
                "a vendored build artifact is not the file that was reviewed. It cannot be rebuilt from this "
                        + "repository and its source is not here, so the hash is the only description of it this "
                        + "repository holds — see third-party/m2/README.md, and re-pin only after refreshing it "
                        + "deliberately from the sibling project.");
    }

    /**
     * The tail is still configured, and it still names this directory.
     *
     * <p>Asserted on the file rather than by resolving an artifact, because the resolution succeeds on a machine
     * that has the plugin installed anyway — which is every machine that has ever built the sibling project, and
     * so exactly the machines where the regression would not show.
     */
    @Test
    void mavenConfigStillPointsAtTheVendoredRepository() {
        Path config = Path.of("..", ".mvn", "maven.config");
        assertTrue(Files.exists(config), ".mvn/maven.config is gone, so nothing adds third-party/m2 to the build");

        String contents = read(config);
        assertTrue(contents.contains("-Dmaven.repo.local.tail=")
                        && contents.contains("third-party/m2"),
                ".mvn/maven.config no longer adds third-party/m2 as a local-repository tail, so the vendored "
                        + "plugin is reachable only on machines that happen to have it installed — which is the "
                        + "state that directory exists to end, and which passes every test on such a machine: "
                        + contents);
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException failed) {
            throw new UncheckedIOException(failed);
        }
    }

    private static String sha256(Path file) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
            }
            return hex.toString();
        } catch (IOException failed) {
            throw new UncheckedIOException(failed);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required of every JVM", impossible);
        }
    }
}
