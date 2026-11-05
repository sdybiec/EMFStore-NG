package com.vellum.workbench.ui;

import java.io.File;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Path;

/**
 * Turns an Eclipse <em>location</em> — the instance area (the workspace), the install root, the
 * {@code osgi.instance.area} system property — into a {@link Path}. The one parse for the whole workbench; it
 * lives in this bundle rather than in {@code com.vellum.workbench.app} because {@link WorkbenchBootstrap} needs
 * it too and a bundle cannot depend upwards.
 *
 * <h2>Why this is not two lines of {@code Path.of(url.toURI())}</h2>
 * Because that is what it was, in three places, and it returns nothing at all for any user whose workspace or
 * install directory has a <b>space</b> in its path.
 *
 * <p>Equinox builds those URLs with {@code File.toURL()} — the deprecated, <em>non-encoding</em> one; see
 * {@code org.eclipse.osgi.internal.location.LocationHelper#buildURL}, whose
 * {@code @SuppressWarnings("deprecation")} is for exactly that call. So a workspace at
 * {@code C:\Users\Jane Doe\git\thing} arrives as {@code file:/C:/Users/Jane Doe/git/thing/}, with a raw space,
 * and {@code URL.toURI()} throws {@code URISyntaxException: Illegal character in path at index 20} on it.
 * Three callers caught that and returned {@code null}, and the three fallbacks were all wrong:
 *
 * <ul>
 *   <li>{@code ChildProcessServerLauncher.installRoot()} → {@code null} → {@code ChildProcessSettings
 *       .bundledDist()} is {@code null} → Start Local Vellum throws <i>"No Vellum server dist found — this host
 *       ships no bundled dist (are you running a dev launch?)"</i>. A <b>packaged product cannot start its own
 *       server</b>, and the message blames a dev launch. On Windows the default install location is under
 *       {@code C:\Program Files\}, so the space is the common case rather than the odd one.</li>
 *   <li>{@code ChildProcessServerLauncher.instanceAreaRoot()} → {@code null} → {@code ChildProcessSettings
 *       .workspaceRoot()} falls back to {@code java.io.tmpdir}, moving the server log, the run-record <em>and
 *       the H2 database</em> out of the workspace. Durable state lands where temp cleaners look, and two
 *       workspaces silently share one server directory. {@link WorkbenchBootstrap#instanceAreaRoot()} resolved
 *       the very same location correctly at the time, so the shell and the server launcher disagreed about where
 *       the workspace was inside one running product — which is the thing that method's javadoc promises cannot
 *       happen, and the reason this class is here and not there.</li>
 *   <li>{@code UiFreezeWatchdog.dumpDir()} → the temp directory, so the freeze dump is not where its own
 *       javadoc promises to put it ("next to where a user would look for a crash log").</li>
 * </ul>
 *
 * <h2>Both forms, which is why it is not {@code URIUtil} either</h2>
 * {@code org.eclipse.core.runtime.URIUtil.toURI(URL)} is the platform's own helper and was already in use here.
 * It is <b>not</b> used, because it is right about one form and wrong about the other: for a {@code file:} URL it
 * re-encodes the path with the multi-argument {@code URI} constructor, which rescues the raw space but
 * <em>double-encodes</em> one that was already encoded. Measured: {@code file:/C:/Users/Jane%20Doe/ws} comes back
 * as a directory named literally {@code Jane%20Doe}. {@code WorkbenchBootstrap}'s javadoc claimed it handled
 * "encoded spaces", which is the single case its technique gets wrong.
 *
 * <p>So the parse tries the <em>strict</em> reading first — {@code new File(new URI(spec))}, correct for an
 * encoded URL — and only on failure falls back to the raw reading that {@code LocationHelper#toFileURL} itself
 * uses, {@code new File(spec.substring(5))}. Both forms resolve, and neither is guessed at.
 *
 * <p>It uses {@code java.io.File} rather than {@code Path.of} on purpose: {@code File} on Windows normalises the
 * leading-slash-before-drive-letter form ({@code /C:/x} → {@code C:\x}) that {@code Path.of} rejects with
 * {@code InvalidPathException}.
 */
public final class PlatformLocations {

    private PlatformLocations() {
    }

    /** The location's directory, or {@code null} when there is no usable one. Never throws. */
    public static Path toPath(URL location) {
        return location == null ? null : toPath(location.toExternalForm());
    }

    /**
     * The directory a location spec names, or {@code null} when {@code spec} is absent, blank or unusable.
     * Accepts a {@code file:} URL in either the encoded or the raw form, and a plain filesystem path.
     */
    public static Path toPath(String spec) {
        if (spec == null || spec.isBlank()) {
            return null;
        }
        try {
            return file(spec.trim()).toPath();
        } catch (RuntimeException unusable) {
            // InvalidPathException from a spec no amount of massaging makes into a path. A caller's own fallback
            // is better than an exception out of a helper every start-up path depends on.
            return null;
        }
    }

    private static File file(String spec) {
        if (!spec.startsWith("file:")) {
            return new File(spec); // already a plain path
        }
        try {
            return new File(new URI(spec));
        } catch (URISyntaxException | IllegalArgumentException raw) {
            // The form Equinox actually emits: file: plus an unencoded absolute path. Not an error case.
            return new File(spec.substring("file:".length()));
        }
    }
}
