package com.humanfactor.emf.repository.clientkit.server;

import java.net.URI;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.BiConsumer;

/**
 * The host-dependent inputs {@link ChildProcessLauncher} needs — everything about launching Local Vellum that a
 * headless embedder and the Eclipse workbench answer differently.
 *
 * <p>This record is the whole reason the launcher can live here. The shipped launcher used to read its port and
 * provider straight from {@code VellumPreferences}, its directories from {@code Platform.getInstanceLocation()} /
 * {@code getInstallLocation()}, and to publish its endpoints into a workbench singleton — three Eclipse touches in
 * a class that is otherwise plain {@code ProcessBuilder} work, and enough to keep the entire thing inside a bundle
 * that only the {@code tycho} profile builds. Naming them as parameters leaves an adapter of a few lines up there
 * and the logic down here, where a build that runs can compile and test it.
 *
 * @param fixedRepositoryPort a pinned repository port, or {@code 0} for an ephemeral one. The admin port always
 *                            floats: it is an internal control channel the user never addresses.
 * @param httpProvider        the child's {@code VELLUM_HTTP_PROVIDER} — {@code "jdk"} keeps the bundled dist lean
 *                            (no embedded Jetty), {@code "auto"} resolves to jdk when Jetty's jars are absent
 * @param dataDir             where the child's H2 database lives, or {@code null} to derive it from
 *                            {@code workspaceDir}. Durable storage is what makes a project's ACL grants survive a
 *                            restart; without it the next session's commit is denied against a fresh, empty server
 * @param workspaceDir        the per-workspace directory holding the log, run-record and (by default) the database,
 *                            or {@code null} to fall back to the system temp directory
 * @param installDir          the product install, whose {@code server/} subdirectory is the bundled dist, or
 *                            {@code null} when there is none to fall back to
 * @param onStarted           called with (repository URI, admin URI) once the child is spawned, so a host can
 *                            publish the admin endpoint it would otherwise have no way to learn. Never {@code null};
 *                            use {@link #NO_PUBLICATION}
 * @param onStopped           called on every teardown path, so a host that published endpoints can retract them.
 *                            Paired with {@code onStarted} deliberately: a one-sided publication seam leaves the
 *                            operator views pointing at a server that is gone
 */
public record ChildProcessSettings(int fixedRepositoryPort, String httpProvider, Path dataDir, Path workspaceDir,
                                   Path installDir, BiConsumer<URI, URI> onStarted, Runnable onStopped) {

    /** For a host with no operator views to point anywhere. */
    public static final BiConsumer<URI, URI> NO_PUBLICATION = (repository, admin) -> { };

    public ChildProcessSettings {
        Objects.requireNonNull(httpProvider, "httpProvider");
        Objects.requireNonNull(onStarted, "onStarted");
        Objects.requireNonNull(onStopped, "onStopped");
        if (fixedRepositoryPort < 0) {
            throw new IllegalArgumentException("fixedRepositoryPort must be >= 0 (0 = ephemeral): "
                    + fixedRepositoryPort);
        }
    }

    /** An ephemeral-port, jdk-hosted child under {@code workspaceDir}, with no bundled dist and no publication. */
    public static ChildProcessSettings under(Path workspaceDir) {
        return new ChildProcessSettings(0, "jdk", null, workspaceDir, null, NO_PUBLICATION, () -> { });
    }

    /** The child's combined stdout/stderr, so a server that starts and never becomes ready is diagnosable. */
    public Path logPath() {
        return workspaceRoot().resolve("vellum-local-server.log");
    }

    /** The durable run-record, a sibling of {@link #logPath()}, so a later session can find and reap an orphan. */
    public Path recordPath() {
        return workspaceRoot().resolve("vellum-local-server.pid");
    }

    /** Where the H2 database lives: {@link #dataDir()} when given, else a directory beside the log. */
    public Path databaseDir() {
        return dataDir != null ? dataDir : workspaceRoot().resolve("vellum-local-server-data");
    }

    /** The bundled server dist, or {@code null} when this host ships none. */
    public Path bundledDist() {
        return installDir == null ? null : installDir.resolve("server");
    }

    private Path workspaceRoot() {
        return workspaceDir != null ? workspaceDir : Path.of(System.getProperty("java.io.tmpdir"));
    }
}
