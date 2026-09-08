package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code com.vellum.emf.ui} stays reusable by an editor that is not ours.
 *
 * <h2>What this is guarding, and why the claim is fragile</h2>
 * {@code VellumUndoAction} is the piece a third-party EMF editor adopts — one {@code createUndoAction()} override
 * and Edit &gt; Undo starts saying which of three things the undo will do. It began inside
 * {@code com.vellum.workbench.emf}, whose only exported package is {@code x-friends}'d to the UI test bundle, and
 * that made two things true at once: an outside editor could not reach the class at all, and the Extended Library
 * sample — the thing an outside author copies — could only reach it through a friendship nobody outside this
 * repository can grant themselves. Wiring the sample from there would have demonstrated a move the reader cannot
 * make, which is worse than leaving the sample unwired.
 *
 * <p>So the action moved to a bundle that requires neither the Vellum workbench nor {@code org.eclipse.ui}, and
 * both editors now consume it exactly as an outsider would. <b>Nothing enforces that but this.</b> The property
 * is a line in a manifest: one {@code Require-Bundle: com.vellum.workbench.ui} added for convenience and the
 * bundle is workbench-only again, with every test still green, the sample still working <em>here</em>, and the
 * only symptom appearing in somebody else's build. It is exactly the shape of silent decay the codebase spends
 * its time on, and the cheapest possible guard is reading the manifest.
 *
 * <h2>Why it lives here</h2>
 * {@code repository-rcp} is Tycho and builds only under the {@code tycho} profile against a pinned Eclipse target
 * platform, so a guard placed there would not run in the ordinary reactor — the same failure mode as no guard.
 * This reads the manifest as text, like its neighbours read Markdown, so it runs on every build.
 */
class ReusableEmfUiBundleTest {

    private static final Path MANIFEST =
            Path.of("..", "repository-rcp", "com.vellum.emf.ui", "META-INF", "MANIFEST.MF");

    /**
     * Nothing from the workbench, and nothing from the Eclipse UI.
     *
     * <p>{@code org.eclipse.ui} is on the list for the same reason as the workbench bundles: an editor built on
     * plain JFace and EMF.Edit, or a headless test of one, should not have to pull in the workbench UI to label
     * an undo. The action needs {@code UndoAction}, JFace's {@code Action} supertypes, and the recorder — the
     * import list is the evidence that it needs nothing else, and the Tycho compile is what proves the list is
     * sufficient rather than aspirational.
     */
    @Test
    void theReusableUiBundleDependsOnNeitherTheWorkbenchNorTheEclipseUi() throws IOException {
        List<String> required = new ArrayList<>();
        for (String entry : dependencies()) {
            if (entry.startsWith("com.vellum.workbench") || entry.equals("org.eclipse.ui")
                    || entry.startsWith("org.eclipse.ui.")) {
                required.add(entry);
            }
        }
        assertTrue(required.isEmpty(),
                "com.vellum.emf.ui exists so an editor that is not ours can use VellumUndoAction. These "
                        + "dependencies would put the Vellum workbench (or the Eclipse UI) behind a one-method "
                        + "override, and the sample editor would go back to demonstrating something a reader "
                        + "cannot copy: " + required);
    }

    /** Exported to everyone. An {@code x-friends} here is the exact restriction the move was made to escape. */
    @Test
    void theActionsPackageIsExportedToEveryone() throws IOException {
        String exports = header("Export-Package");
        assertTrue(exports.contains("com.vellum.emf.ui"),
                "the package carrying VellumUndoAction must be exported, or no editor can adopt it: " + exports);
        assertFalse(exports.contains("x-friends") || exports.contains("x-internal"),
                "an x-friends/x-internal export names the bundles allowed to use this, and a third-party editor "
                        + "cannot add itself to that list — which is the restriction this bundle was created to "
                        + "escape: " + exports);
    }

    /** Every bundle and package this manifest depends on, from {@code Require-Bundle} and {@code Import-Package}. */
    private static List<String> dependencies() throws IOException {
        List<String> entries = new ArrayList<>();
        for (String header : List.of("Require-Bundle", "Import-Package")) {
            for (String entry : header(header).split(",")) {
                String trimmed = entry.trim();
                if (!trimmed.isEmpty()) {
                    entries.add(trimmed.split(";")[0].trim()); // drop directives like ;visibility:=reexport
                }
            }
        }
        return entries;
    }

    /**
     * One header's value, with OSGi's line continuations joined.
     *
     * <p>A manifest wraps at 72 bytes and continues with a leading space, so a header read line-by-line is a
     * fragment — and a fragment is how a guard like this misses the entry it was written to catch.
     */
    private static String header(String name) throws IOException {
        StringBuilder value = new StringBuilder();
        boolean inside = false;
        for (String line : Files.readAllLines(MANIFEST, StandardCharsets.UTF_8)) {
            if (line.startsWith(" ")) {
                if (inside) {
                    value.append(line.substring(1));
                }
                continue;
            }
            inside = line.startsWith(name + ":");
            if (inside) {
                value.append(line.substring(name.length() + 1).trim());
            }
        }
        return value.toString();
    }
}
