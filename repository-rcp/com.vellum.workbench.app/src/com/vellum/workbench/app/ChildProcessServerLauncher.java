package com.vellum.workbench.app;

import com.humanfactor.emf.repository.clientkit.server.LocalServerConfig;
import com.humanfactor.emf.repository.clientkit.server.LocalServerException;
import com.humanfactor.emf.repository.clientkit.server.LocalServerLauncher;
import com.humanfactor.emf.repository.clientkit.server.LocalServerRecord;
import com.humanfactor.emf.repository.clientkit.server.LocalServerRegistry;
import com.humanfactor.emf.repository.clientkit.server.ServerHandle;
import com.vellum.workbench.ui.preferences.VellumPreferences;
import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.stream.Stream;
import org.eclipse.core.runtime.Platform;

/**
 * The shipped product's binding of the M3 {@link LocalServerLauncher} (drill-down
 * {@code vellum-rcp-local-server-and-acl.md}, Part A): it launches the bundled Local Vellum as a <b>child JVM</b>
 * running {@code com.humanfactor.emf.repository.launch.ServerLauncher}, never linking {@code repository-server} into
 * an OSGi bundle (ADR 0001 — the server dist is a launch resource, not an OSGi dependency). The child runs
 * standalone on a free port, plaintext, seeded with an {@code admin/admin} operator for the trial, and persists to a
 * per-workspace H2 file so its projects and ACL grants survive a restart (§A.6); the controller polls its
 * {@code /readyz} to readiness and the workbench then connects to it like any other server.
 *
 * <p>The server dist (a directory of the server jars) is located from {@code -Dvellum.server.dist} /
 * {@code VELLUM_SERVER_DIST} (a directory, or a literal classpath), falling back to a {@code server/} directory next
 * to the product install. If none is found the launch fails with an actionable message rather than a broken process.
 */
public final class ChildProcessServerLauncher implements LocalServerLauncher {

    private static final String SERVER_MAIN = "com.humanfactor.emf.repository.launch.ServerLauncher";

    /** The child's main class — used by the reaper to recognise our server in a process command line (§A.10.3). */
    static String serverMainClass() {
        return SERVER_MAIN;
    }

    @Override
    public ServerHandle launch(LocalServerConfig config) {
        String classpath = resolveServerClasspath();
        // Preference override: a fixed repository port (Vellum ▸ Local Vellum), else an ephemeral free port. The admin
        // port always floats — it is an internal control channel the user never addresses.
        int configuredPort = VellumPreferences.getLocalPort();
        int repositoryPort = configuredPort > 0 ? configuredPort : freePort();
        int adminPort = freePort();
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String token = UUID.randomUUID().toString(); // ties the run-record to this child (identity, §A.10.3)

        ProcessBuilder builder = new ProcessBuilder(java, "-cp", classpath, SERVER_MAIN);
        builder.environment().put("VELLUM_REPOSITORY_PORT", Integer.toString(repositoryPort));
        builder.environment().put("VELLUM_ADMIN_PORT", Integer.toString(adminPort));
        builder.environment().put("VELLUM_USERS", "admin:admin"); // the trial operator (drill-down Part A)
        // Run the trial on the `local` provider so admin is a real, manageable credential (the User Management view
        // works out of the box): admin/admin logs in against the seeded bootstrap admin, and the kept VELLUM_USERS
        // above still resolves the default operator to `admin`.
        builder.environment().put("VELLUM_AUTH_PROVIDER", "local");
        builder.environment().put("VELLUM_AUTH_LOCAL_BOOTSTRAP_USERNAME", "admin");
        builder.environment().put("VELLUM_AUTH_LOCAL_BOOTSTRAP_PASSWORD", "admin");
        // Passed now so a future /readyz token echo can give a definitive identity match (§A.10.9); harmless if unused.
        builder.environment().put("VELLUM_INSTANCE_TOKEN", token);
        // Our PID so the child self-reaps if the workbench dies abruptly (a hard kill or an error that skips the
        // orderly Stop/preShutdown teardown) — otherwise a persistent child keeps the workspace H2 files locked.
        builder.environment().put("VELLUM_PARENT_PID", Long.toString(ProcessHandle.current().pid()));
        // Persist to a per-workspace H2 file (drill-down §A.6, persistence modes) so the server's projects AND their
        // ACL grants survive a restart — otherwise a checked-out project's owner grant is lost when the trial server
        // stops, and the next session's commit is denied ("may not WRITE") against a fresh, empty server. Best-effort:
        // if durable storage can't be provisioned, fall back to the in-memory (ephemeral) server rather than fail.
        boolean persistent = false;
        try {
            Path dataDir = serverDataDir();
            Files.createDirectories(dataDir);
            String dbBase = dataDir.resolve("db").toAbsolutePath().toString().replace('\\', '/');
            builder.environment().put("VELLUM_DB_URL", "jdbc:h2:file:" + dbBase);
            persistent = true;
        } catch (IOException | RuntimeException durableStorageUnavailable) {
            // leave VELLUM_DB_URL unset — the child runs in-memory; the run-record below stays ephemeral to match
        }
        // HTTP provider (Vellum ▸ Local Vellum). Default "jdk": the bundled dist stays lean — repository-server +
        // repository-core + slf4j-api + the h2 driver, no embedded Jetty — and Local Vellum is single-user, so the
        // fast, small JDK host suits it over Jetty's HTTP/2/WebSocket machinery. "auto" resolves to jdk when Jetty's
        // jars are absent (safe); "jetty" only works if the user points the dist at a build that includes them. (h2 is
        // the runtime dep that lets VELLUM_DB_URL's jdbc:h2:file: database open; without it the child fails at boot.)
        builder.environment().put("VELLUM_HTTP_PROVIDER", VellumPreferences.getLocalHttpProvider());
        // Publish version events over the GET /projects/{id}/events SSE stream so a second client connected to this
        // Local Vellum auto-updates the moment another commits — the multi-user "watch it update live" demo path.
        // This is the launcher default too; set explicitly so the behavior is unmistakable and survives a default flip.
        builder.environment().put("VELLUM_EVENTS_ENABLED", "true");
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
        URI baseUri = URI.create("http://localhost:" + repositoryPort);
        // Durable run-record so a later session can find & reap this child if we exit without stopping it (§A.10).
        // Best-effort like the log: an unwritable workspace disables reaping for the session rather than failing.
        try {
            registry().write(new LocalServerRecord(process.pid(), repositoryPort, adminPort, baseUri, token,
                    System.currentTimeMillis(), persistent)); // persistent ⇒ a later session adopts it (§A.10.4)
        } catch (RuntimeException recordUnavailable) {
            // ignore — the process still starts; orphan reaping simply won't have a record to work from
        }
        // Publish the admin endpoint (a random port) so the operator views can reach /admin/* — otherwise unknowable.
        com.vellum.workbench.ui.session.OperatorEndpoints.setEmbedded(
                baseUri, URI.create("http://localhost:" + adminPort));
        return new ProcessServerHandle(process, baseUri);
    }

    /** The registry over the run-record, written on launch and deleted on teardown — next to the server log. */
    static LocalServerRegistry registry() {
        return new LocalServerRegistry(recordPath());
    }

    /**
     * Deletes the local server's durable state — the run-record and the H2 database directory
     * ({@link #serverDataDir()}) — so the next launch starts from an empty server (the Reset action). Best-effort and
     * recursive; returns {@code true} when nothing is left behind. Only safe when no local server is running: the
     * database file must not be held open, so the caller gates this on the server being stopped.
     */
    static boolean deleteDurableState() {
        registry().delete();
        Path dataDir = serverDataDir();
        if (!Files.exists(dataDir)) {
            return true;
        }
        try (Stream<Path> tree = Files.walk(dataDir)) {
            tree.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException stillInUse) {
                    // best-effort: a locked file leaves partial state; the final existence check reports the outcome
                }
            });
        } catch (IOException walkFailed) {
            return false;
        }
        return !Files.exists(dataDir);
    }

    /** The run-record path: a sibling of {@link #serverLogPath()} in the workspace (drill-down §A.10.2). */
    static Path recordPath() {
        return serverLogPath().resolveSibling("vellum-local-server.pid");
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

    /**
     * The directory holding the local server's durable H2 database — a stable per-workspace location (the Eclipse
     * instance area, or the system temp directory as a fallback) so its projects and ACLs survive restarts. Shared
     * shape with {@link #serverLogPath()}: both live in the workspace so a "reset local server" could clear them.
     */
    static Path serverDataDir() {
        // Preference override (Vellum ▸ Local Vellum): a user-chosen data directory, used verbatim. Reset targets the
        // same directory, since deleteDurableState() also calls this.
        String configured = VellumPreferences.getLocalDataDir();
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured);
        }
        Path dir = instanceAreaRoot();
        if (dir == null) {
            dir = Path.of(System.getProperty("java.io.tmpdir"));
        }
        return dir.resolve("vellum-local-server-data");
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
     * install. Throws {@link LocalServerException} with guidance when neither resolves, or when a resolved directory
     * exists but does not actually hold the server jar (an empty {@code target/server-dist} after a {@code mvn clean},
     * for instance) — otherwise the child JVM would boot with an empty classpath and die with a cryptic
     * {@code ClassNotFoundException: } {@value #SERVER_MAIN} that reads like a code bug rather than a missing build.
     */
    private static String resolveServerClasspath() {
        String configured = System.getProperty("vellum.server.dist");
        if (configured == null || configured.isBlank()) {
            configured = System.getenv("VELLUM_SERVER_DIST");
        }
        if (configured != null && !configured.isBlank()) {
            Path candidate = Path.of(configured);
            // A directory is validated as a dist (must contain the server jar); a non-directory is a literal
            // classpath the caller supplied, trusted verbatim.
            return Files.isDirectory(candidate)
                    ? directoryClasspath(candidate, "from vellum.server.dist / VELLUM_SERVER_DIST")
                    : configured;
        }
        Path bundled = installServerDir();
        if (bundled != null && Files.isDirectory(bundled)) {
            return directoryClasspath(bundled, "the bundled <install>/server directory");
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

    /**
     * The {@code dir/*} launch classpath for a server-dist directory, first checking it actually carries the server
     * jar (the artifact holding {@value #SERVER_MAIN}). An existing-but-empty or incomplete directory throws an
     * actionable {@link LocalServerException} here — before a child JVM is spawned against a classpath that cannot
     * load the main class.
     */
    private static String directoryClasspath(Path dir, String origin) {
        if (!containsServerJar(dir)) {
            throw new LocalServerException("The Vellum server dist at " + dir.toAbsolutePath() + " (" + origin
                    + ") is empty or missing the server jar, so " + SERVER_MAIN + " is not on the launch classpath. "
                    + "Build it with `mvn -pl repository-server package` (which populates "
                    + "repository-server/target/server-dist — the directory a development launch points at), or set "
                    + "vellum.server.dist / VELLUM_SERVER_DIST to a populated server-dist directory.");
        }
        return dir.toAbsolutePath() + File.separator + "*";
    }

    /** Whether {@code dir} holds the {@code repository-server-*.jar} that carries {@value #SERVER_MAIN}. */
    private static boolean containsServerJar(Path dir) {
        try (Stream<Path> entries = Files.list(dir)) {
            return entries.map(path -> path.getFileName().toString())
                    .anyMatch(name -> name.startsWith("repository-server") && name.endsWith(".jar"));
        } catch (IOException unreadable) {
            return false;
        }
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
        public OptionalLong pid() {
            return OptionalLong.of(process.pid());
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
            } finally {
                registry().delete(); // the record's process is gone — clear it on every teardown path
                com.vellum.workbench.ui.session.OperatorEndpoints.clearEmbedded();
            }
        }
    }
}
