package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.vellum.workbench.ui.PlatformLocations;
import java.io.File;
import java.net.URL;
import java.nio.file.Path;
import org.eclipse.core.runtime.URIUtil;
import org.junit.Test;

/**
 * A space in the workspace or install path must not make an Eclipse location unresolvable — in <em>either</em>
 * of the two forms such a location arrives in.
 *
 * <h2>The defect this pins</h2>
 * Three call sites parsed an Eclipse location with {@code Path.of(url.toURI())} or
 * {@code new URI(spec).getPath()}. Equinox builds those URLs with {@code File.toURL()} — the deprecated,
 * non-encoding one ({@code LocationHelper#buildURL}, whose {@code @SuppressWarnings("deprecation")} is for that
 * call) — so a workspace at {@code C:\Users\Jane Doe\ws} arrives as {@code file:/C:/Users/Jane Doe/ws/} with a
 * raw space, and {@code URL.toURI()} throws on it. All three callers caught that and returned {@code null}, and
 * all three fallbacks were wrong — the worst being {@code installRoot()}, whose {@code null} makes Start Local
 * Vellum refuse with <i>"this host ships no bundled dist (are you running a dev launch?)"</i>. A packaged
 * product under {@code C:\Program Files\} could not start its own server.
 *
 * <h2>And the opposite defect, which is why {@code URIUtil} is not the answer</h2>
 * A fourth call site, {@code WorkbenchBootstrap.instanceAreaRoot()}, used the platform's own
 * {@link URIUtil#toURI(URL)} and was right about the raw form — so the shell and the server launcher disagreed
 * about where the workspace was inside one running product. But that helper is wrong about the <em>other</em>
 * form: it re-encodes a {@code file:} path, so an already-encoded one double-encodes. Its old javadoc claimed it
 * made "encoded spaces" resolve, which is the single case it gets wrong.
 * {@link #the_platform_helper_really_does_double_encode_an_encoded_path} pins that against the real
 * {@code URIUtil}, so neither this reasoning nor those two javadocs can go quietly stale.
 *
 * <h2>What is asserted and what is only reasoned</h2>
 * Every case below runs here, on this platform. The Windows-shaped specs exercise the same parse that Windows
 * takes, but the leading-slash-before-drive-letter normalisation ({@code /C:/x} → {@code C:\x}) is
 * {@code java.io.File}'s job on Windows and is <b>not</b> observable on a POSIX JVM, where {@code /C:/x} is
 * simply a valid path. So {@link #a_windows_style_spec_keeps_its_drive_and_space} asserts the space and the
 * drive letter survive and deliberately does not assert the separator.
 *
 * <p>There is a <b>second</b> thing a POSIX run cannot see, and this class shipped broken on it for four days:
 * {@code File.toURL()} goes through {@code getAbsolutePath()}, which on Windows prepends the current drive. A
 * relative-to-the-root literal like {@code /home/jane/ws} therefore comes back out of a round trip as
 * {@code C:\home\jane\ws}, and an expectation written as the same literal differs from it by exactly
 * {@code C:}. On Linux both sides are drive-less and the asymmetry is invisible — so any expectation compared
 * against something that has been through an absolutising API has to be absolutised the same way, and
 * {@link #a_location_url_is_parsed_the_same_way_as_its_spec} is the one case here that does.
 */
public class AWorkspacePathWithASpaceStillResolvesTest {

    /** The reported path of the one Windows machine this project builds on. */
    private static final String REPORTED_WINDOWS_WORKSPACE = "/C:/Users/Scott Dybiec/git/EMFStore-NG";

    @Test
    public void an_unencoded_file_url_with_a_space_resolves_rather_than_returning_null() {
        Path resolved = PlatformLocations.toPath("file:/home/jane/My Workspace/ws/");

        assertEquals("the raw form Equinox emits must parse, not fall through to a null",
                new File("/home/jane/My Workspace/ws").toPath(), resolved);
    }

    @Test
    public void a_percent_encoded_file_url_decodes_to_the_same_directory() {
        assertEquals("the encoded and raw forms must name one directory",
                PlatformLocations.toPath("file:/home/jane/My Workspace/ws/"),
                PlatformLocations.toPath("file:/home/jane/My%20Workspace/ws/"));
    }

    @Test
    public void an_encoded_path_is_decoded_once_and_not_twice() {
        Path resolved = PlatformLocations.toPath("file:/home/jane/My%20Workspace/ws/");

        assertFalse("a double-encoded parse yields a directory named literally 'My%20Workspace': " + resolved,
                resolved.toString().contains("%20"));
        assertTrue("the space must be a space: " + resolved, resolved.toString().contains("My Workspace"));
    }

    @Test
    public void a_windows_style_spec_keeps_its_drive_and_space() {
        Path resolved = PlatformLocations.toPath("file:" + REPORTED_WINDOWS_WORKSPACE);

        assertTrue("the space must survive the parse: " + resolved,
                resolved.toString().contains("Scott Dybiec"));
        assertTrue("the drive letter must survive the parse: " + resolved,
                resolved.toString().contains("C:"));
    }

    @Test
    public void a_plain_path_is_taken_as_one() {
        assertEquals(new File("/var/tmp/ws").toPath(), PlatformLocations.toPath("/var/tmp/ws"));
    }

    @Test
    public void nothing_resolves_to_null_so_callers_can_choose_their_own_fallback() {
        assertNull("absent", PlatformLocations.toPath((String) null));
        assertNull("blank", PlatformLocations.toPath("   "));
        assertNull("a null URL", PlatformLocations.toPath((URL) null));
    }

    /**
     * The {@code URL} overload agrees with the {@code String} one, on a URL built the way Equinox builds one.
     *
     * <p>The expectation is <b>absolutised</b>, and that is the whole of what this test got wrong when it was
     * written: {@code File.toURL()} calls {@code getAbsolutePath()}, so on Windows the URL carries the current
     * drive and the resolved path reads {@code C:\home\jane\My Workspace\ws} while a bare literal reads
     * {@code \home\jane\My Workspace\ws}. {@code getAbsoluteFile()} is identity on a POSIX JVM, which is why
     * nothing here could notice; on Windows it is the drive the URL already picked up.
     */
    @Test
    public void a_location_url_is_parsed_the_same_way_as_its_spec() throws Exception {
        File workspace = new File("/home/jane/My Workspace/ws");
        @SuppressWarnings("deprecation") // the constructor Equinox uses, which is the point of the test
        URL asEquinoxBuildsIt = workspace.toURL();

        assertEquals("a URL built the way Equinox builds one must resolve back to the same directory",
                workspace.getAbsoluteFile().toPath(),
                PlatformLocations.toPath(asEquinoxBuildsIt));
    }

    /**
     * The guard against the fix being cosmetic: {@code URL.toURI()} — what three call sites used — really does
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
                    + "sites this fix replaced were not broken for the reason PlatformLocations documents");
        } catch (java.net.URISyntaxException expected) {
            assertTrue("the failure must be about the space: " + expected.getMessage(),
                    expected.getMessage().contains("Illegal character in path"));
        }
    }

    /**
     * The other half of the same guard, and the reason {@link PlatformLocations} does not simply delegate to the
     * platform: {@code URIUtil} re-encodes a {@code file:} path, so an already-encoded one comes back with a
     * literal {@code %20} in it. Asserted against the real {@code URIUtil} rather than a replica — if the
     * platform fixes this, the right response is to delete {@link PlatformLocations} and delegate, and this
     * failure is the notice to do so.
     */
    @Test
    public void the_platform_helper_really_does_double_encode_an_encoded_path() throws Exception {
        @SuppressWarnings("deprecation")
        URL encoded = new URL("file:/home/jane/My%20Workspace/ws/");

        File viaPlatform = URIUtil.toFile(URIUtil.toURI(encoded));

        assertTrue("URIUtil is expected to double-encode, which is why it is not used: " + viaPlatform,
                viaPlatform.getPath().contains("%20"));
        assertFalse("...and PlatformLocations must not: " + PlatformLocations.toPath(encoded),
                PlatformLocations.toPath(encoded).toString().contains("%20"));
    }
}
