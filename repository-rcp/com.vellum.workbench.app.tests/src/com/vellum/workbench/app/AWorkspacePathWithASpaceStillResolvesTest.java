package com.vellum.workbench.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.net.URL;
import java.nio.file.Path;
import org.junit.Test;

/**
 * A space in the workspace or install path must not make an Eclipse location unresolvable.
 *
 * <h2>The defect this pins</h2>
 * Three call sites parsed an Eclipse location with {@code Path.of(url.toURI())} or
 * {@code new URI(spec).getPath()}. Equinox builds those URLs with {@code File.toURL()} — the deprecated,
 * non-encoding one ({@code LocationHelper#buildURL}, whose {@code @SuppressWarnings("deprecation")} is for that
 * call) — so a workspace at {@code C:\Users\Jane Doe\ws} arrives as {@code file:/C:/Users/Jane Doe/ws/} with a
 * raw space, and {@code URL.toURI()} throws {@code URISyntaxException} on it. All three callers caught that and
 * returned {@code null}, and all three fallbacks were wrong — the worst being {@code installRoot()}, whose
 * {@code null} makes Start Local Vellum refuse with <i>"this host ships no bundled dist (are you running a dev
 * launch?)"</i>. A packaged product under {@code C:\Program Files\} could not start its own server.
 *
 * <h2>What is asserted and what is only reasoned</h2>
 * Every case below runs here, on this platform. The Windows-shaped specs exercise the same parse that Windows
 * takes, but the leading-slash-before-drive-letter normalisation ({@code /C:/x} → {@code C:\x}) is
 * {@code java.io.File}'s job on Windows and is <b>not</b> observable on a POSIX JVM, where {@code /C:/x} is
 * simply a valid path. So {@link #a_windows_style_spec_keeps_its_drive_and_space} asserts the space survives and
 * deliberately does not assert the separator — the drive-letter half rests on {@code java.io.File}'s documented
 * behaviour and on the fact that this is the same construction Equinox itself uses, not on a run.
 */
public class AWorkspacePathWithASpaceStillResolvesTest {

    /** The reported path of the one Windows machine this project builds on. */
    private static final String REPORTED_WINDOWS_WORKSPACE = "/C:/Users/Scott Dybiec/git/EMFStore-NG";

    @Test
    public void an_unencoded_file_url_with_a_space_resolves_rather_than_returning_null() {
        Path resolved = PlatformPaths.fromLocationSpec("file:/home/jane/My Workspace/ws/");

        assertEquals("the raw form Equinox emits must parse, not fall through to a null",
                new File("/home/jane/My Workspace/ws").toPath(), resolved);
    }

    @Test
    public void a_percent_encoded_file_url_decodes_to_the_same_directory() {
        assertEquals("the encoded and raw forms must name one directory",
                PlatformPaths.fromLocationSpec("file:/home/jane/My Workspace/ws/"),
                PlatformPaths.fromLocationSpec("file:/home/jane/My%20Workspace/ws/"));
    }

    @Test
    public void a_windows_style_spec_keeps_its_drive_and_space() {
        Path resolved = PlatformPaths.fromLocationSpec("file:" + REPORTED_WINDOWS_WORKSPACE);

        assertTrue("the space must survive the parse: " + resolved,
                resolved.toString().contains("Scott Dybiec"));
        assertTrue("the drive letter must survive the parse: " + resolved,
                resolved.toString().contains("C:"));
    }

    @Test
    public void a_plain_path_is_taken_as_one() {
        assertEquals(new File("/var/tmp/ws").toPath(), PlatformPaths.fromLocationSpec("/var/tmp/ws"));
    }

    @Test
    public void nothing_resolves_to_null_so_callers_can_choose_their_own_fallback() {
        assertNull("absent", PlatformPaths.fromLocationSpec(null));
        assertNull("blank", PlatformPaths.fromLocationSpec("   "));
        assertNull("a null URL", PlatformPaths.fromLocationUrl(null));
    }

    @Test
    public void a_location_url_is_parsed_the_same_way_as_its_spec() throws Exception {
        @SuppressWarnings("deprecation") // the constructor Equinox uses, which is the point of the test
        URL asEquinoxBuildsIt = new File("/home/jane/My Workspace/ws").toURL();

        assertEquals("a URL built the way Equinox builds one must resolve back to the same directory",
                new File("/home/jane/My Workspace/ws").toPath(),
                PlatformPaths.fromLocationUrl(asEquinoxBuildsIt));
    }

    /**
     * The guard against the fix being cosmetic: {@code URL.toURI()} — what all three call sites used — really does
     * throw on what {@code File.toURL()} really does produce. If a future JDK encodes in {@code File.toURL()} or
     * tolerates the space in {@code URI}, this fails and the defect above is no longer the one described.
     */
    @Test
    public void the_old_parse_really_does_fail_on_what_equinox_really_does_emit() throws Exception {
        @SuppressWarnings("deprecation")
        URL equinoxStyle = new File("/home/jane/My Workspace/ws").toURL();

        assertTrue("File.toURL() is expected to leave the space raw: " + equinoxStyle,
                equinoxStyle.toExternalForm().contains("My Workspace"));
        try {
            equinoxStyle.toURI();
            throw new AssertionError("URL.toURI() no longer throws on an unencoded space, so the three call "
                    + "sites this fix replaced were not broken for the reason PlatformPaths documents");
        } catch (java.net.URISyntaxException expected) {
            assertTrue("the failure must be about the space: " + expected.getMessage(),
                    expected.getMessage().contains("Illegal character in path"));
        }
    }
}
