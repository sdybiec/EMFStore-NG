package com.vellum.workbench.app;

import java.io.File;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Path;

/**
 * Turns an Eclipse <em>location</em> — the instance area (the workspace), the install root, the
 * {@code osgi.instance.area} system property — into a {@link Path}.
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
 * Every caller caught that and returned {@code null}, and the three fallbacks were all wrong:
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
 *       workspaces silently share one server directory.</li>
 *   <li>{@code UiFreezeWatchdog.dumpDir()} → the temp directory, so the freeze dump is not where its own
 *       javadoc promises to put it ("next to where a user would look for a crash log").</li>
 * </ul>
 *
 * <h2>The parse mirrors the platform's own</h2>
 * {@code LocationHelper#toFileURL} does precisely this: try {@code new File(new URI(spec))}, and on
 * {@code URISyntaxException} or {@code IllegalArgumentException} fall back to {@code new File(spec.substring(5))}.
 * Copying that shape is deliberate — it accepts both the encoded form ({@code %20}) and the raw one Equinox
 * actually emits, and it uses {@code java.io.File} rather than {@code Path.of} on purpose: {@code File} on
 * Windows normalises the leading-slash-before-drive-letter form ({@code /C:/x} → {@code C:\x}) that
 * {@code Path.of} rejects with {@code InvalidPathException}.
 *
 * <p>Could live in the kit, where a plain-Maven test would reach it in milliseconds instead of needing a Tycho
 * build. It stays here because what it parses is Eclipse-shaped, and because the app test fragment
 * ({@code com.vellum.workbench.app.tests}) now reaches package-private members of this bundle for 3.6 s — which
 * is the whole reason that fragment was built.
 */
final class PlatformPaths {

    private PlatformPaths() {
    }

    /** The location's directory, or {@code null} when there is no usable one. Never throws. */
    static Path fromLocationUrl(URL location) {
        return location == null ? null : fromLocationSpec(location.toExternalForm());
    }

    /**
     * The directory a location spec names, or {@code null} when {@code spec} is absent, blank or unusable.
     * Accepts a {@code file:} URL in either the encoded or the raw form, and a plain filesystem path.
     */
    static Path fromLocationSpec(String spec) {
        if (spec == null || spec.isBlank()) {
            return null;
        }
        try {
            return file(spec.trim()).toPath();
        } catch (RuntimeException unusable) {
            // InvalidPathException from a spec no amount of massaging makes into a path. A caller's own fallback
            // (the temp directory, or refusing to launch with a message that names the real cause) is better than
            // an exception out of a diagnostic helper.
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
