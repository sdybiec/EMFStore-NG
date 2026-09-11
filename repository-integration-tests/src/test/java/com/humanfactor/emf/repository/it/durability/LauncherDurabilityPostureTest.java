package com.humanfactor.emf.repository.it.durability;

import com.humanfactor.emf.repository.h2.H2ForcingFileSystem;
import com.humanfactor.emf.repository.launch.ServerLauncher;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The one junction the two halves of the durability-posture story do not cover between them: that a real
 * deployment classpath resolves the <em>real</em> H2 provider through the launcher's own configuration path.
 *
 * <h2>Which half this is</h2>
 * {@code H2ForcingDurabilityTest} proves the provider rewrites a file-backed URL.
 * {@code ServerLauncherDurabilityBannerTest} proves the launcher routes a URL through whatever provider claims
 * it and that the banner reports a rewrite as {@code [forced writes]} — but it does so with a stand-in provider,
 * because {@code repository-h2} depends on {@code repository-server} and can never be on that module's test
 * classpath. So both halves pass in a world where nothing connects them, and this is the test that would fail if
 * {@code repository-h2} fell off a deployment's classpath or its service registration were lost.
 *
 * <p>It asserts on {@link ServerLauncher.Config#jdbcUrl()} rather than on the printed line because the URL is
 * exactly what the banner reads: the posture is derived from the configured URL differing from the opened one.
 */
class LauncherDurabilityPostureTest {

    @TempDir
    Path dir;

    private String fileUrl(String name) {
        return "jdbc:h2:file:" + dir.resolve(name).toAbsolutePath()
                + ";WRITE_DELAY=0;DB_CLOSE_ON_EXIT=FALSE;TRACE_LEVEL_FILE=0";
    }

    /**
     * Forced writes requested on a file-backed H2 node: the launcher's config path really finds the shipped
     * provider, and the URL the node would open is not the URL the operator wrote.
     */
    @Test
    void aFileBackedNodeWithForcedWritesOpensARewrittenUrl() {
        String configured = fileUrl("posture");

        ServerLauncher.Config config = ServerLauncher.Config.fromEnvironment(Map.of(
                "VELLUM_DB_URL", configured,
                "VELLUM_DB_FORCE_WRITES", "true"));

        assertNotEquals(configured, config.jdbcUrl(),
                "the launcher opened the URL the operator wrote, so no provider claimed it — the banner would "
                        + "report [no forced writes] and it would be right, because nothing is being forced");
        assertTrue(config.jdbcUrl().contains(H2ForcingFileSystem.SCHEME + ":"),
                "the URL changed but not through the forcing scheme: " + config.jdbcUrl());
        assertTrue(H2ForcingFileSystem.isRegistered(),
                "the URL names a scheme H2 has never been told about, which fails at open rather than at boot");
    }

    /**
     * The same node without the setting opens exactly what was configured.
     *
     * <p>The control arm, and not a formality: if {@code forceWritesIfRequested} ignored the flag and always
     * routed, the case above would still pass and every node would silently pay ~3.2 fsyncs a commit.
     */
    @Test
    void withoutTheSettingTheUrlIsUntouched() {
        String configured = fileUrl("untouched");

        ServerLauncher.Config config = ServerLauncher.Config.fromEnvironment(
                Map.of("VELLUM_DB_URL", configured));

        assertEquals(configured, config.jdbcUrl(),
                "the default node was routed through a durability provider it did not ask for");
    }

    /**
     * An engine no provider can assure still refuses to boot, with the refusal arriving from the launcher's
     * config path rather than from somewhere deeper.
     *
     * <p>This is the boundary that makes {@code [no forced writes]} meaningful: the marker says Vellum is adding
     * nothing, and it is only honest as long as asking for something Vellum cannot supply is loud.
     */
    @Test
    void anUnassurableEngineRefusesAtConfigTime() {
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> ServerLauncher.Config.fromEnvironment(Map.of(
                        "VELLUM_DB_URL", "jdbc:mysql://db:3306/vellum",
                        "VELLUM_DB_FORCE_WRITES", "true")));

        assertTrue(refused.getMessage().contains("repository-h2"),
                "the refusal must name the artifact that supplies a provider: " + refused.getMessage());
    }
}
