package com.humanfactor.emf.repository.clientkit.server;

import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Launches the bundled Local Vellum as a <b>child JVM</b> (M3; drill-down
 * {@code vellum-rcp-local-server-and-acl.md}, Part A) — the production {@link LocalServerLauncher}.
 *
 * <p>The child runs {@code com.humanfactor.emf.repository.launch.ServerLauncher} standalone on a free port,
 * plaintext, seeded with an {@code admin/admin} operator for the trial, persisting to an H2 file so its projects
 * <em>and their ACL grants</em> survive a restart. {@code repository-server} is never linked in: the main class is a
 * string and the dist a launch resource (ADR 0001), which is what lets this sit in the kit rather than beside the
 * server. {@link LocalServerController} polls {@code /readyz} to readiness; the host then connects to it like any
 * other server.
 *
 * <h2>Why this is here and not in the workbench</h2>
 * It used to be {@code com.vellum.workbench.app.ChildProcessServerLauncher} — the only production implementation of
 * this seam, in a bundle {@code repository-rcp} declares only under the {@code tycho} profile. The default build
 * compiled none of it. The seam was thoroughly tested against fakes and the one thing that actually launches a
 * server was not built, and its own tests ({@code ServerDistResolutionTest}) sat in the same profile-gated place.
 *
 * <p>Three Eclipse touches were holding a plain-Java class up there: preferences, {@code Platform} locations, and
 * publishing the admin endpoint into a workbench singleton. All three are now {@link ChildProcessSettings}
 * parameters, so the workbench keeps an adapter that answers them and everything below is testable by any build.
 */
public final class ChildProcessLauncher implements LocalServerLauncher {

    /** The child's main class. A string, deliberately: linking it would drag the server tier into the kit. */
    public static final String SERVER_MAIN = "com.humanfactor.emf.repository.launch.ServerLauncher";

    private final ChildProcessSettings settings;

    public ChildProcessLauncher(ChildProcessSettings settings) {
        this.settings = java.util.Objects.requireNonNull(settings, "settings");
    }

    @Override
    public ServerHandle launch(LocalServerConfig config) {
        String classpath = resolveServerClasspath();
        int repositoryPort = settings.fixedRepositoryPort() > 0 ? settings.fixedRepositoryPort() : freePort();
        int adminPort = freePort();
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String token = UUID.randomUUID().toString(); // ties the run-record to this child (identity, §A.10.3)

        ProcessBuilder builder = new ProcessBuilder(java, "-cp", classpath, SERVER_MAIN);
        boolean persistent = configure(builder, repositoryPort, adminPort, token);
        redirectOutput(builder);

        Process process;
        try {
            process = builder.start();
        } catch (IOException failed) {
            throw new LocalServerException("could not start the Local Vellum JVM for '" + config.serverId() + "'",
                    failed);
        }
        URI baseUri = URI.create("http://localhost:" + repositoryPort);
        URI adminUri = URI.create("http://localhost:" + adminPort);
        try {
            // Durable run-record so a later session can find and reap this child if we exit without stopping it
            // (§A.10). Best-effort like the log: an unwritable workspace disables reaping rather than failing.
            registry().write(new LocalServerRecord(process.pid(), repositoryPort, adminPort, baseUri, token,
                    System.currentTimeMillis(), persistent)); // persistent ⇒ a later session adopts it (§A.10.4)
        } catch (RuntimeException recordUnavailable) {
            // ignore — the process still starts; orphan reaping simply won't have a record to work from
        }
        settings.onStarted().accept(baseUri, adminUri); // the admin port is random, so unpublished is unknowable
        return new ProcessServerHandle(process, baseUri, registry(), settings.onStopped());
    }

    /**
     * The environment the child boots with. Returns whether durable storage was provisioned.
     *
     * <p>Package-private so {@code ChildProcessLauncherTest} can read the map without spawning a JVM. Every entry
     * here is a separate decision about the trial server's posture and each fails quietly when it goes missing, so
     * the map is worth asserting directly rather than inferring from a launched process.
     */
    boolean configure(ProcessBuilder builder, int repositoryPort, int adminPort, String token) {
        Map<String, String> env = builder.environment();
        env.put("VELLUM_REPOSITORY_PORT", Integer.toString(repositoryPort));
        env.put("VELLUM_ADMIN_PORT", Integer.toString(adminPort));
        env.put("VELLUM_USERS", "admin:admin"); // the trial operator (drill-down Part A)
        // Run the trial on the `local` provider so admin is a real, manageable credential (the User Management view
        // works out of the box): admin/admin logs in against the seeded bootstrap admin, and the kept VELLUM_USERS
        // above still resolves the default operator to `admin`.
        env.put("VELLUM_AUTH_PROVIDER", "local");
        env.put("VELLUM_AUTH_LOCAL_BOOTSTRAP_USERNAME", "admin");
        env.put("VELLUM_AUTH_LOCAL_BOOTSTRAP_PASSWORD", "admin");
        // Passed now so a future /readyz token echo can give a definitive identity match (§A.10.9); harmless if unused.
        env.put("VELLUM_INSTANCE_TOKEN", token);
        // Our PID so the child self-reaps if the host dies abruptly (a hard kill, or an error that skips the orderly
        // teardown) — otherwise a persistent child keeps the workspace H2 files locked.
        env.put("VELLUM_PARENT_PID", Long.toString(ProcessHandle.current().pid()));
        // The HTTP host. "jdk" keeps the bundled dist lean — repository-server + repository-core + slf4j-api + the h2
        // driver, no embedded Jetty — and Local Vellum is single-user, so the small JDK host suits it.
        env.put("VELLUM_HTTP_PROVIDER", settings.httpProvider());
        // Publish version events over the SSE stream so a second client auto-updates the moment another commits —
        // the multi-user "watch it update live" path. Set explicitly so it survives a default flip.
        env.put("VELLUM_EVENTS_ENABLED", "true");
        // Persist to an H2 file (§A.6) so projects AND their ACL grants survive a restart — otherwise a checked-out
        // project's owner grant is lost when the trial server stops, and the next session's commit is denied
        // ("may not WRITE") against a fresh, empty server. Best-effort: fall back to in-memory rather than fail.
        try {
            Path dataDir = settings.databaseDir();
            Files.createDirectories(dataDir);
            // WRITE_DELAY=0 is not decoration and is not H2's default. Measured by killing a committing JVM:
            // with H2's default write delay a run that had acknowledged tens of thousands of commits recovered
            // all but the last fraction of a second of them, and a short run reopened as an empty database.
            // This launcher exists so a Workbench user's projects and ACL grants survive a restart; without the
            // parameter they survive a clean shutdown and not a crash, which is the case they need it for.
            // DB_CLOSE_DELAY=-1 is the other half, and a different failure (D-208). Every JDBC store in this
            // server opens and closes a connection per operation -- DriverManagerDataSource says so -- and H2
            // closes a FILE-backed database the moment its last session goes, running a full store compaction
            // on the way out. So in the gap between any two operations the whole store was compacted and then
            // reopened. Measured in the downstream product that embeds this: a 235 MB WriteBuffer inside
            // FileStore.compactStore, reached through JdbcConnection.close(), on an import performing tens of
            // thousands of writes. Safe here because this is a child process: H2's DB_CLOSE_ON_EXIT still
            // closes the database when that process exits, which is the only way this launcher ends it.
            env.put("VELLUM_DB_URL",
                    "jdbc:h2:file:" + dataDir.resolve("db").toAbsolutePath().toString().replace('\\', '/')
                            + ";WRITE_DELAY=0;DB_CLOSE_DELAY=-1");
            return true;
        } catch (IOException | RuntimeException durableStorageUnavailable) {
            return false; // VELLUM_DB_URL unset — the child runs in-memory; the run-record stays ephemeral to match
        }
    }

    /**
     * Sends the child's combined output to a log file, so a boot failure (bad classpath, missing dependency, port
     * bind) is diagnosable — a handler points the user at this path when the server never becomes ready.
     */
    private void redirectOutput(ProcessBuilder builder) {
        builder.redirectErrorStream(true);
        try {
            Path log = settings.logPath();
            Files.createDirectories(log.getParent());
            builder.redirectOutput(ProcessBuilder.Redirect.to(log.toFile()));
        } catch (IOException | RuntimeException logUnavailable) {
            builder.redirectOutput(ProcessBuilder.Redirect.DISCARD); // never fail a launch over logging
        }
    }

    /** The registry over the run-record, written on launch and deleted on teardown — next to the server log. */
    public LocalServerRegistry registry() {
        return new LocalServerRegistry(settings.recordPath());
    }

    /**
     * Deletes the local server's durable state — the run-record and the H2 database directory — so the next launch
     * starts from an empty server (the Reset action). Best-effort and recursive; returns {@code true} when nothing is
     * left behind. Only safe when no local server is running: the database file must not be held open, so the caller
     * gates this on the server being stopped.
     */
    public boolean deleteDurableState() {
        registry().delete();
        Path dataDir = settings.databaseDir();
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
     * The classpath to launch the server with: {@code vellum.server.dist} / {@code VELLUM_SERVER_DIST} (a directory →
     * its {@code /*} jar glob, or a literal classpath used verbatim), else the host's bundled dist. Throws
     * {@link LocalServerException} with guidance when neither resolves, or when a resolved directory exists but does
     * not hold the server jar — otherwise the child JVM boots with an empty classpath and dies with a cryptic
     * {@code ClassNotFoundException} that reads like a code bug rather than a missing build.
     */
    private String resolveServerClasspath() {
        String configured = System.getProperty("vellum.server.dist");
        if (configured == null || configured.isBlank()) {
            configured = System.getenv("VELLUM_SERVER_DIST");
        }
        if (configured != null && !configured.isBlank()) {
            return classpathForConfiguredDist(configured);
        }
        Path bundled = settings.bundledDist();
        if (bundled != null && Files.isDirectory(bundled)) {
            return directoryClasspath(bundled, "the bundled <install>/server directory");
        }
        String checked = bundled == null
                ? "this host ships no bundled dist (are you running a dev launch?)"
                : "looked under " + bundled.toAbsolutePath();
        throw new LocalServerException("No Vellum server dist found — " + checked + ". "
                + "Set -Dvellum.server.dist=<dir of server jars> (or the VELLUM_SERVER_DIST environment variable, or "
                + "a literal classpath), or place the server dist under <install>/server. A packaged product ships "
                + "the dist automatically; a development launch needs this pointed at repository-server's build "
                + "output.");
    }

    /**
     * Resolve a launch classpath from an explicit {@code vellum.server.dist} / {@code VELLUM_SERVER_DIST} value. A
     * non-directory is a literal classpath, trusted verbatim. A directory carrying the server jar is used as a
     * {@code dir/*} glob. A directory that does not — the classic dev mistake of pointing one directory off, at
     * {@code target} or {@code target/classes} instead of the assembled {@code target/server-dist} — is recovered to
     * a nearby {@code server-dist} when one exists, and otherwise fails with an actionable message.
     */
    public static String classpathForConfiguredDist(String configured) {
        // A value carrying the platform's path separator is a multi-entry classpath and cannot be a directory, so
        // it is returned before anything tries to read it as a path. Not a shortcut — Path.of THROWS on such a
        // value on Windows, where entries look like `C:\a;C:\b` and a colon outside position 1 is not a legal
        // path character. On Linux the same string is `/a:/b`, which parses as a perfectly good (if nonexistent)
        // path, so the isDirectory test below said false and the literal was returned by accident. That is why
        // this was invisible here and fatal there: LocalServerChildProcessTest passes java.class.path verbatim,
        // exactly as a developer does with -Dvellum.server.dist, and the InvalidPathException surfaced as
        // "failed to launch local server" with nothing about a path in it.
        if (configured.indexOf(File.pathSeparatorChar) >= 0) {
            return configured;
        }
        Path candidate;
        try {
            candidate = Path.of(configured);
        } catch (java.nio.file.InvalidPathException notAPath) {
            return configured; // some other spelling this platform rejects; trust it as a literal classpath
        }
        if (!Files.isDirectory(candidate)) {
            return configured;
        }
        if (containsServerJar(candidate)) {
            return candidate.toAbsolutePath() + File.separator + "*";
        }
        Path recovered = nearbyServerDist(candidate);
        if (recovered != null) {
            return recovered.toAbsolutePath() + File.separator + "*";
        }
        throw distMissing(candidate, "from vellum.server.dist / VELLUM_SERVER_DIST");
    }

    /**
     * The {@code dir/*} launch classpath for a server-dist directory, first checking it actually carries the server
     * jar. An existing-but-empty directory throws here — before a child JVM is spawned against a classpath that
     * cannot load the main class.
     */
    private static String directoryClasspath(Path dir, String origin) {
        if (!containsServerJar(dir)) {
            throw distMissing(dir, origin);
        }
        return dir.toAbsolutePath() + File.separator + "*";
    }

    /**
     * The actionable failure for a directory that does not carry the server jar. Names the common dev mistake, so a
     * misconfiguration reads as one rather than surfacing later as a cryptic {@code ClassNotFoundException}.
     */
    private static LocalServerException distMissing(Path dir, String origin) {
        return new LocalServerException("The Vellum server dist at " + dir.toAbsolutePath() + " (" + origin
                + ") is empty or missing the server jar, so " + SERVER_MAIN + " is not on the launch classpath. "
                + "That directory holds compiled classes, not the launchable dist: point vellum.server.dist / "
                + "VELLUM_SERVER_DIST at repository-server/target/server-dist (not target or target/classes), and "
                + "build it with `mvn -pl repository-server package`, which assembles that directory (the server jar "
                + "plus its runtime dependencies — the classpath a development launch needs).");
    }

    /**
     * Best-effort recovery for the common dev misconfiguration where the dist points one directory off — at
     * {@code repository-server/target} or {@code .../target/classes} rather than the assembled
     * {@code .../target/server-dist}. Looks for a {@code server-dist} child or sibling that carries the server jar.
     */
    private static Path nearbyServerDist(Path configured) {
        for (Path candidate : List.of(configured.resolve("server-dist"), configured.resolveSibling("server-dist"))) {
            if (Files.isDirectory(candidate) && containsServerJar(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    /** Whether {@code dir} holds the {@code repository-server-*.jar} that carries {@link #SERVER_MAIN}. */
    private static boolean containsServerJar(Path dir) {
        try (Stream<Path> entries = Files.list(dir)) {
            return entries.map(path -> path.getFileName().toString())
                    .anyMatch(name -> name.startsWith("repository-server") && name.endsWith(".jar"));
        } catch (IOException unreadable) {
            return false;
        }
    }

    /** A {@link ServerHandle} over the launched child process. */
    static final class ProcessServerHandle implements ServerHandle {

        private final Process process;
        private final URI baseUri;
        private final LocalServerRegistry registry;
        private final Runnable onStopped;

        ProcessServerHandle(Process process, URI baseUri, LocalServerRegistry registry, Runnable onStopped) {
            this.process = process;
            this.baseUri = baseUri;
            this.registry = registry;
            this.onStopped = onStopped;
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

        /**
         * Stops the child and does not return until it is actually gone.
         *
         * <p>The forcible kill used to be issued and not waited on, so a graceful stop that timed out left this
         * returning while the child was still dying. A caller that stops a server and then touches its workspace
         * was racing it — and on Windows that race is an error rather than a no-op, because a file another process
         * holds open cannot be deleted there at all. Waiting is what makes "stopped" mean stopped.
         */
        @Override
        public void stop() {
            process.destroy();
            try {
                if (!process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                    process.destroyForcibly().waitFor(5, java.util.concurrent.TimeUnit.SECONDS);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
            } finally {
                registry.delete(); // the record's process is gone — clear it on every teardown path
                onStopped.run();   // ...and let the host retract whatever it published on start
            }
        }
    }
}
