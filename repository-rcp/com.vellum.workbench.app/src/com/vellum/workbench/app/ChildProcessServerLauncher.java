package com.vellum.workbench.app;

import com.humanfactor.emf.repository.clientkit.server.LocalServerConfig;
import com.humanfactor.emf.repository.clientkit.server.LocalServerException;
import com.humanfactor.emf.repository.clientkit.server.LocalServerLauncher;
import com.humanfactor.emf.repository.clientkit.server.ServerHandle;
import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import org.eclipse.core.runtime.Platform;

/**
 * The shipped product's binding of the M3 {@link LocalServerLauncher} (drill-down
 * {@code vellum-rcp-local-server-and-acl.md}, Part A): it launches the bundled Local Vellum as a <b>child JVM</b>
 * running {@code com.humanfactor.emf.repository.launch.ServerLauncher}, never linking {@code repository-server} into
 * an OSGi bundle (ADR 0001 — the server dist is a launch resource, not an OSGi dependency). The child runs
 * standalone/in-memory on a free port, plaintext, seeded with an {@code admin/admin} operator for the trial; the
 * controller polls its {@code /readyz} to readiness and the workbench then connects to it like any other server.
 *
 * <p>The server dist (a directory of the server jars) is located from {@code -Dvellum.server.dist} /
 * {@code VELLUM_SERVER_DIST} (a directory, or a literal classpath), falling back to a {@code server/} directory next
 * to the product install. If none is found the launch fails with an actionable message rather than a broken process.
 */
public final class ChildProcessServerLauncher implements LocalServerLauncher {

    private static final String SERVER_MAIN = "com.humanfactor.emf.repository.launch.ServerLauncher";

    @Override
    public ServerHandle launch(LocalServerConfig config) {
        String classpath = resolveServerClasspath();
        int repositoryPort = freePort();
        int adminPort = freePort();
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();

        ProcessBuilder builder = new ProcessBuilder(java, "-cp", classpath, SERVER_MAIN);
        builder.environment().put("VELLUM_REPOSITORY_PORT", Integer.toString(repositoryPort));
        builder.environment().put("VELLUM_ADMIN_PORT", Integer.toString(adminPort));
        builder.environment().put("VELLUM_USERS", "admin:admin"); // the trial operator (drill-down Part A)
        // Force the JDK (com.sun) HTTP provider so the bundled dist stays minimal — the repository-server +
        // repository-core + slf4j-api jars only, no embedded Jetty. (Verified: this trio boots to /readyz=200.)
        builder.environment().put("VELLUM_HTTP_PROVIDER", "jdk");
        // Capture the child's combined output to a log file so a boot failure (bad classpath, missing dependency,
        // port bind) is diagnosable — the handler points the user at this path when the server never gets ready.
        Path log = serverLogPath();
        try {
            Files.createDirectories(log.getParent());
            builder.redirectErrorStream(true);
            builder.redirectOutput(ProcessBuilder.Redirect.to(log.toFile()));
        } catch (IOException | RuntimeException logUnavailable) {
            builder.redirectErrorStream(true);
            builder.redirectOutput(ProcessBuilder.Redirect.DISCARD); // best effort — never fail the launch over logging
        }

        Process process;
        try {
            process = builder.start();
        } catch (IOException failed) {
            throw new LocalServerException("could not start the Local Vellum JVM for '" + config.serverId() + "'",
                    failed);
        }
        return new ProcessServerHandle(process, URI.create("http://localhost:" + repositoryPort));
    }

    /**
     * Where the launched child's combined stdout/stderr is written, so a server that starts but never reaches
     * {@code /readyz} can be diagnosed. Prefers the Eclipse instance area (the workspace); falls back to the system
     * temp directory when it can't be resolved.
     */
    static Path serverLogPath() {
        Path dir = instanceAreaRoot();
        if (dir == null) {
            dir = Path.of(System.getProperty("java.io.tmpdir"));
        }
        return dir.resolve("vellum-local-server.log");
    }

    private static Path instanceAreaRoot() {
        try {
            var instance = Platform.getInstanceLocation();
            if (instance == null || instance.getURL() == null) {
                return null;
            }
            return Path.of(instance.getURL().toURI());
        } catch (RuntimeException | java.net.URISyntaxException unresolved) {
            return null;
        }
    }

    /** A free TCP port, chosen by binding an ephemeral socket and releasing it for the child to claim. */
    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        } catch (IOException failed) {
            throw new LocalServerException("no free port available for Local Vellum", failed);
        }
    }

    /**
     * The classpath to launch the server with: the value of {@code vellum.server.dist} (a directory → its
     * {@code /*} jar glob, or a literal classpath used verbatim), else a {@code server/} directory beside the
     * install. Throws {@link LocalServerException} with guidance when neither resolves.
     */
    private static String resolveServerClasspath() {
        String configured = System.getProperty("vellum.server.dist");
        if (configured == null || configured.isBlank()) {
            configured = System.getenv("VELLUM_SERVER_DIST");
        }
        if (configured != null && !configured.isBlank()) {
            Path candidate = Path.of(configured);
            return Files.isDirectory(candidate) ? candidate.toAbsolutePath() + File.separator + "*" : configured;
        }
        Path bundled = installServerDir();
        if (bundled != null && Files.isDirectory(bundled)) {
            return bundled.toAbsolutePath() + File.separator + "*";
        }
        String checked = bundled == null
                ? "the product install location could not be resolved (are you running a dev/PDE launch?)"
                : "looked under " + bundled.toAbsolutePath();
        throw new LocalServerException("No Vellum server dist found — " + checked + ". "
                + "Set -Dvellum.server.dist=<dir of server jars> (or the VELLUM_SERVER_DIST environment variable, or "
                + "a literal classpath), or place the server dist under <install>/server. A packaged product ships "
                + "the dist automatically; a development launch needs this pointed at repository-server's build "
                + "output.");
    }

    /** The {@code server/} directory next to the running product install, or {@code null} if it can't be resolved. */
    private static Path installServerDir() {
        try {
            var install = Platform.getInstallLocation();
            if (install == null || install.getURL() == null) {
                return null;
            }
            return Path.of(install.getURL().toURI()).resolve("server");
        } catch (RuntimeException | java.net.URISyntaxException unresolved) {
            return null;
        }
    }

    /** A {@link ServerHandle} over the launched child process. */
    static final class ProcessServerHandle implements ServerHandle {

        private final Process process;
        private final URI baseUri;

        ProcessServerHandle(Process process, URI baseUri) {
            this.process = process;
            this.baseUri = baseUri;
        }

        @Override
        public URI baseUri() {
            return baseUri;
        }

        @Override
        public boolean isAlive() {
            return process.isAlive();
        }

        @Override
        public void stop() {
            process.destroy();
            try {
                if (!process.waitFor(java.time.Duration.ofSeconds(5).toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly();
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
            }
        }
    }
}
