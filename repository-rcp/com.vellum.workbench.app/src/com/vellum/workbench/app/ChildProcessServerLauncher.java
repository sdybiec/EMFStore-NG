package com.vellum.workbench.app;

import com.humanfactor.emf.repository.clientkit.server.ChildProcessLauncher;
import com.humanfactor.emf.repository.clientkit.server.ChildProcessSettings;
import com.humanfactor.emf.repository.clientkit.server.LocalServerConfig;
import com.humanfactor.emf.repository.clientkit.server.LocalServerLauncher;
import com.humanfactor.emf.repository.clientkit.server.LocalServerRegistry;
import com.humanfactor.emf.repository.clientkit.server.ServerHandle;
import com.vellum.workbench.ui.preferences.VellumPreferences;
import java.net.URI;
import java.nio.file.Path;
import java.util.function.BiConsumer;
import org.eclipse.core.runtime.Platform;

/**
 * The workbench's binding of the M3 {@link LocalServerLauncher}: it answers the three questions
 * {@link ChildProcessSettings} asks and delegates every one of the answers to
 * {@link ChildProcessLauncher}, which does the launching.
 *
 * <h2>Why it is a thin adapter now</h2>
 * This class used to <em>be</em> the launcher — classpath resolution, environment assembly, {@code ProcessBuilder},
 * the run-record, the process handle — roughly three hundred lines of plain Java sitting in an OSGi bundle that
 * {@code repository-rcp} declares only under the {@code tycho} profile. So the only production implementation of
 * the seam was in a module the default build does not compile, and its own tests
 * ({@code ServerDistResolutionTest}) were in the same profile-gated place. The seam was well tested against fakes
 * and the thing that actually launches a server was neither built nor run.
 *
 * <p>Three Eclipse touches were holding it here: the {@code Vellum ▸ Local Vellum} preferences, {@code Platform}'s
 * instance and install locations, and publishing the admin endpoint into {@code OperatorEndpoints}. Those are what
 * remains — the workbench answers them, the kit launches.
 */
public final class ChildProcessServerLauncher implements LocalServerLauncher {

    /** The child's main class — used by the reaper to recognise our server in a process command line (§A.10.3). */
    static String serverMainClass() {
        return ChildProcessLauncher.SERVER_MAIN;
    }

    @Override
    public ServerHandle launch(LocalServerConfig config) {
        return launcher().launch(config);
    }

    /** The kit launcher over the workbench's current answers. Cheap: these are preference reads and a Platform call. */
    private static ChildProcessLauncher launcher() {
        return new ChildProcessLauncher(settings());
    }

    /**
     * The workbench's answers. The repository port may be pinned by preference; the admin port always floats, since
     * it is an internal control channel the user never addresses.
     */
    private static ChildProcessSettings settings() {
        String configuredDataDir = VellumPreferences.getLocalDataDir();
        Path dataDir = configuredDataDir == null || configuredDataDir.isBlank() ? null : Path.of(configuredDataDir);
        BiConsumer<URI, URI> publish = (repository, admin) ->
                com.vellum.workbench.ui.session.OperatorEndpoints.setEmbedded(repository, admin);
        Runnable retract = () -> com.vellum.workbench.ui.session.OperatorEndpoints.clearEmbedded();
        return new ChildProcessSettings(Math.max(0, VellumPreferences.getLocalPort()),
                VellumPreferences.getLocalHttpProvider(), dataDir, instanceAreaRoot(), installRoot(), publish,
                retract);
    }

    /** The registry over the run-record, written on launch and deleted on teardown — next to the server log. */
    static LocalServerRegistry registry() {
        return launcher().registry();
    }

    /**
     * Deletes the local server's durable state — the run-record and the H2 database directory — so the next launch
     * starts from an empty server (the Reset action). Only safe when no local server is running.
     */
    static boolean deleteDurableState() {
        return launcher().deleteDurableState();
    }

    /** Where the launched child's combined stdout/stderr is written, for the handler to point a user at. */
    static Path serverLogPath() {
        return settings().logPath();
    }

    /** The directory holding the local server's durable H2 database (the Reset action targets the same one). */
    static Path serverDataDir() {
        return settings().databaseDir();
    }

    /** The run-record path: a sibling of {@link #serverLogPath()} in the workspace (drill-down §A.10.2). */
    static Path recordPath() {
        return settings().recordPath();
    }

    /** Resolve a launch classpath from an explicit dist setting — see {@link ChildProcessLauncher}. */
    public static String classpathForConfiguredDist(String configured) {
        return ChildProcessLauncher.classpathForConfiguredDist(configured);
    }

    /** The Eclipse instance area (the workspace), or {@code null} when it cannot be resolved. */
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

    /** The running product install, whose {@code server/} subdirectory is the bundled dist; {@code null} if unknown. */
    private static Path installRoot() {
        try {
            var install = Platform.getInstallLocation();
            if (install == null || install.getURL() == null) {
                return null;
            }
            return Path.of(install.getURL().toURI());
        } catch (RuntimeException | java.net.URISyntaxException unresolved) {
            return null;
        }
    }
}
