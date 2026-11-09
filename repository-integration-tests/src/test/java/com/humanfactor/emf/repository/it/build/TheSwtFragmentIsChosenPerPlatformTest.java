package com.humanfactor.emf.repository.it.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * <b>Every platform the RCP tree builds for must select the SWT fragment for that platform.</b>
 *
 * <h2>The defect this pins</h2>
 * SWT ships one artifact per OS/arch and there is no portable one, so {@code com.vellum.rcp.ui} — the one module
 * that compiles against SWT in the default reactor — names its fragment through a {@code swt.fragment} property.
 * That property's comment in the root POM read <i>"the default is this project's CI and development host; the
 * profiles below name the rest"</i> and <b>there were no such profiles</b>. The property was a single
 * hard-coded {@code org.eclipse.swt.gtk.linux.x86_64}, so the module could not build on Windows or macOS at all:
 *
 * <pre>
 *   Could not resolve dependencies for project com.humanfactor.emf:com.vellum.rcp.ui:jar:0.2.3
 *   dependency: org.eclipse.platform:org.eclipse.swt.gtk.linux.x86_64:jar:3.135.0 (provided)
 * </pre>
 *
 * reported from a Windows build. It was latent for a day because the module was declared after
 * {@code repository-integration-tests}, so the integration tests failed on stale bytecode first and this module
 * showed as {@code SKIPPED}.
 *
 * <h2>Why this is not a copy of the POM</h2>
 * A test that listed "windows → win32.win32.x86_64" beside a POM saying the same thing would assert nothing. Both
 * halves here are <b>derived</b> instead:
 *
 * <ul>
 *   <li><b>Which platforms must be covered</b> comes from {@code repository-rcp/pom.xml}'s Tycho
 *       {@code <environments>} — this project's own statement of what it builds, in a different file and for a
 *       different build system. That is the shape of the defect exactly: the Tycho side named three platforms and
 *       the Maven side served one.</li>
 *   <li><b>What each fragment must be called</b> comes from SWT's own naming rule,
 *       {@code org.eclipse.swt.<ws>.<os>.<arch>}, applied to the environment triple. Nothing is written down
 *       twice.</li>
 * </ul>
 *
 * <p>One-directional, like {@code AdrIndexTest}'s index check: every Tycho environment needs a fragment, and a
 * fragment for a platform Tycho does not build is fine. {@code macosx/cocoa/aarch64} is exactly that — the
 * Tycho side omits it deliberately (no aarch64 macOS launcher in the pinned platform, see that POM) while the
 * SWT jar for it exists, so an Apple Silicon developer can still build the plain-Maven kit.
 *
 * <h2>The one thing written by hand, and the guard on it</h2>
 * {@link #JDK_ARCH} maps Tycho's arch vocabulary to the JDK's {@code os.arch}: Tycho says {@code x86_64}
 * throughout, while the JDK says {@code amd64} on Windows and Linux and {@code x86_64} only on Intel macOS. That
 * is JDK and Tycho vocabulary rather than a restatement of the POM, so it lives here.
 *
 * <p>{@link #activationMatches} is a <b>partial model of Maven's own profile activator</b>, which is a replica
 * and therefore a thing that can drift. {@link #everyActivationIsOneThisTestCanModel()} is what stops the drift
 * being silent: it refuses any {@code <os>} activation using a condition this file does not implement — a
 * {@code <version>}, or a negated value — rather than quietly answering about a POM it has mis-read.
 */
class TheSwtFragmentIsChosenPerPlatformTest {

    /** The prefix every SWT fragment shares; the rest is {@code <ws>.<os>.<arch>}. */
    private static final String SWT = "org.eclipse.swt.";

    /**
     * Tycho's arch spelling to the JDK's {@code os.arch}, which is the one mapping this file states rather than
     * derives. Tycho writes {@code x86_64} on every platform; the JDK writes {@code amd64} on Windows and Linux.
     */
    private static final Map<String, String> JDK_ARCH = Map.of(
            "linux:x86_64", "amd64",
            "win32:x86_64", "amd64",
            "macosx:x86_64", "x86_64");

    /** Floors, so a parse that finds nothing fails loudly instead of passing vacuously. */
    private static final int FEWEST_PLAUSIBLE_ENVIRONMENTS = 3;
    private static final int FEWEST_PLAUSIBLE_FRAGMENT_SOURCES = 2;

    /** A machine, as Maven's profile activator sees one. */
    private record Platform(String osName, String osArch) {

        @Override
        public String toString() {
            return osName + " / " + osArch;
        }
    }

    /** One place the root POM states a fragment: the base properties, or a profile with an {@code <os>} guard. */
    private record FragmentSource(String profileId, Map<String, String> osConditions, String fragment) {

        boolean isDefault() {
            return osConditions.isEmpty();
        }

        @Override
        public String toString() {
            return isDefault() ? "the default property" : profileId + " " + osConditions;
        }
    }

    // -------------------------------------------------------------------------------------------------------------

    @Test
    void everyPlatformTheRcpTreeBuildsForHasTheSwtFragmentForThatPlatform() throws Exception {
        List<FragmentSource> sources = fragmentSources();
        List<Map<String, String>> environments = tychoEnvironments();

        assertTrue(environments.size() >= FEWEST_PLAUSIBLE_ENVIRONMENTS,
                "found only " + environments.size() + " Tycho <environment> entries in repository-rcp/pom.xml, "
                        + "under the floor of " + FEWEST_PLAUSIBLE_ENVIRONMENTS + "; the scan is looking in the "
                        + "wrong place and an empty list makes every assertion below vacuous");

        Map<String, String> wrong = new TreeMap<>();
        for (Map<String, String> environment : environments) {
            Platform platform = platformOf(environment);
            String expected = SWT + environment.get("ws") + "." + environment.get("os") + "."
                    + environment.get("arch");
            Optional<String> selected = selectedFragment(sources, platform);
            if (selected.isEmpty() || !expected.equals(selected.get())) {
                wrong.put(platform + " (Tycho " + environment.get("os") + "/" + environment.get("ws") + "/"
                        + environment.get("arch") + ")", selected.orElse("<nothing>") + ", wanted " + expected);
            }
        }

        assertEquals(Map.of(), wrong,
                "the RCP tree declares a Tycho <environment> for these platforms and the root POM's "
                        + "swt.fragment does not name the SWT fragment for them, so com.vellum.rcp.ui cannot "
                        + "compile there — which is a dependency-resolution failure on a developer's machine and "
                        + "nothing on CI. Add an <os>-activated profile per platform; the fragment is named "
                        + "org.eclipse.swt.<ws>.<os>.<arch>, derived from the environment itself:\n  " + wrong);
    }

    /**
     * A profile's fragment has to agree with the platform it activates on.
     *
     * <p>The realistic typo is a copy-pasted profile whose activation was updated and whose fragment was not,
     * which {@link #everyPlatformTheRcpTreeBuildsForHasTheSwtFragmentForThatPlatform()} catches only for the
     * three platforms Tycho names. This covers the rest — the aarch64 profiles have no Tycho environment to be
     * derived from, so without this they could say anything.
     */
    @Test
    void everyProfileFragmentAgreesWithTheWindowingSystemItActivatesOn() throws Exception {
        List<FragmentSource> sources = fragmentSources();
        Map<String, String> disagreeing = new TreeMap<>();

        for (FragmentSource source : sources) {
            if (source.isDefault()) {
                continue;
            }
            String tail = source.fragment().substring(SWT.length());
            String expectedWsAndOs = switch (osTokenOf(source)) {
                case "windows" -> "win32.win32";
                case "mac" -> "cocoa.macosx";
                case "linux" -> "gtk.linux";
                default -> null;
            };
            if (expectedWsAndOs == null || !tail.startsWith(expectedWsAndOs + ".")) {
                disagreeing.put(source.toString(), source.fragment()
                        + (expectedWsAndOs == null ? " (this test cannot tell which OS that activation means)"
                                : ", wanted " + SWT + expectedWsAndOs + ".<arch>"));
            }
        }

        assertEquals(Map.of(), disagreeing,
                "these profiles activate on one platform and name another platform's SWT fragment, which builds "
                        + "nothing anywhere: the activation decides when the profile fires and the fragment "
                        + "decides what it asks for, and a copy-paste updates one of them:\n  " + disagreeing);
    }

    /** Two profiles that fire together would make the chosen fragment depend on POM order. */
    @Test
    void noTwoProfilesClaimTheSamePlatform() throws Exception {
        List<FragmentSource> sources = fragmentSources();
        Map<String, List<String>> contested = new TreeMap<>();

        for (Platform platform : platformsWorthAsking(sources)) {
            List<String> firing = sources.stream().filter(s -> !s.isDefault())
                    .filter(s -> activationMatches(s.osConditions(), platform))
                    .map(FragmentSource::toString).toList();
            if (firing.size() > 1) {
                contested.put(platform.toString(), firing);
            }
        }

        assertEquals(Map.of(), contested,
                "more than one swt.fragment profile activates on these platforms, so which fragment a build gets "
                        + "depends on the order the profiles happen to be declared in — a build that works and "
                        + "a build that cannot resolve, decided by an edit somewhere else in the file:\n  "
                        + contested);
    }

    /**
     * The naming rule produces a real artifact, checked for the one platform this machine can check.
     *
     * <p>Without this the two assertions above are a string game: they would hold just as well if SWT's fragments
     * were called something else entirely. This machine's own fragment has to be in the local repository, because
     * the reactor has just compiled the module that depends on it.
     */
    @Test
    void theFragmentForThisMachineIsAnArtifactThatReallyExists() throws Exception {
        List<FragmentSource> sources = fragmentSources();
        Platform here = new Platform(System.getProperty("os.name"), System.getProperty("os.arch"));
        Optional<String> fragment = selectedFragment(sources, here);

        assertTrue(fragment.isPresent(),
                "no swt.fragment is selected for this machine (" + here + "), so the build that just ran cannot "
                        + "have compiled com.vellum.rcp.ui — which means either this test's model of Maven's "
                        + "activation is wrong or the POM has lost its default");

        String version = property("swt.version").orElseThrow(
                () -> new IllegalStateException("the root POM states no swt.version, so the fragment this test "
                        + "is about has no coordinate to look for"));
        Path jar = Path.of(System.getProperty("user.home"), ".m2", "repository", "org", "eclipse", "platform",
                fragment.get(), version, fragment.get() + "-" + version + ".jar");

        assertTrue(Files.exists(jar),
                "the fragment this POM selects for " + here + " is " + fragment.get() + ":" + version + " and no "
                        + "such jar is in the local repository:\n  " + jar + "\nEither the naming rule this test "
                        + "derives (org.eclipse.swt.<ws>.<os>.<arch>) no longer matches what SWT publishes, or "
                        + "the module that depends on it did not build. Run `mvn -B -ntp install -DskipTests`.");
    }

    /**
     * The anti-drift guard on this file's replica of Maven's activator.
     *
     * <p>{@link #activationMatches} implements {@code family}, {@code name} and {@code arch} and nothing else.
     * Maven also supports {@code <version>} and a leading {@code !} for negation; a POM using either would be
     * mis-modelled here, and the failure mode is the worst kind — the assertions above would keep passing while
     * answering about a POM nobody has read correctly. So this refuses the condition instead.
     */
    @Test
    void everyActivationIsOneThisTestCanModel() throws Exception {
        List<FragmentSource> sources = fragmentSources();
        Map<String, String> unmodelled = new TreeMap<>();

        for (FragmentSource source : sources) {
            for (Map.Entry<String, String> condition : source.osConditions().entrySet()) {
                boolean known = List.of("family", "name", "arch").contains(condition.getKey());
                if (!known) {
                    unmodelled.put(source.profileId(), "<" + condition.getKey() + "> is not implemented here");
                } else if (condition.getValue().startsWith("!")) {
                    unmodelled.put(source.profileId(), "negated <" + condition.getKey() + ">: "
                            + condition.getValue());
                }
            }
        }

        assertEquals(Map.of(), unmodelled,
                "these swt.fragment profiles activate on conditions this test does not implement, so its answers "
                        + "about which fragment a platform gets would be guesses. Either express the activation "
                        + "with family/name/arch, or teach activationMatches the condition — do not leave it, "
                        + "because the other assertions here would go on passing:\n  " + unmodelled);
    }

    @Test
    void theScanFoundSomethingToGradeAtAll() throws Exception {
        List<FragmentSource> sources = fragmentSources();

        assertTrue(sources.size() >= FEWEST_PLAUSIBLE_FRAGMENT_SOURCES,
                "found only " + sources + " places stating swt.fragment, under the floor of "
                        + FEWEST_PLAUSIBLE_FRAGMENT_SOURCES + "; with one or none every platform resolves to the "
                        + "same fragment and this whole file would pass by finding nothing to disagree with");
        assertTrue(sources.stream().anyMatch(FragmentSource::isDefault),
                "no default swt.fragment outside a profile, so a build on a platform no profile matches has no "
                        + "fragment at all and fails with an unresolved property rather than a clear message: "
                        + sources);
        assertFalse(sources.stream().anyMatch(s -> !s.fragment().startsWith(SWT)),
                "something stating swt.fragment does not name an SWT fragment, so this file is reading the wrong "
                        + "property: " + sources);
    }

    // -------------------------------------------------------------------------------------------------------------

    /** Every place the root POM states {@code swt.fragment}, with the {@code <os>} guard that gates it. */
    private static List<FragmentSource> fragmentSources() throws Exception {
        Element project = parse(repoRoot().resolve("pom.xml"));
        List<FragmentSource> sources = new ArrayList<>();

        child(project, "properties").flatMap(p -> child(p, "swt.fragment"))
                .ifPresent(f -> sources.add(new FragmentSource("<properties>", Map.of(), text(f))));

        for (Element profile : children(child(project, "profiles").orElse(null), "profile")) {
            Optional<Element> fragment = child(profile, "properties").flatMap(p -> child(p, "swt.fragment"));
            if (fragment.isEmpty()) {
                continue;
            }
            Map<String, String> conditions = new LinkedHashMap<>();
            child(profile, "activation").flatMap(a -> child(a, "os")).ifPresent(os -> {
                for (Element condition : children(os, null)) {
                    conditions.put(condition.getTagName(), text(condition));
                }
            });
            sources.add(new FragmentSource(child(profile, "id").map(TheSwtFragmentIsChosenPerPlatformTest::text)
                    .orElse("<profile with no id>"), conditions, text(fragment.get())));
        }
        return sources;
    }

    /** The {@code os}/{@code ws}/{@code arch} triples the RCP tree's Tycho build declares. */
    private static List<Map<String, String>> tychoEnvironments() throws Exception {
        Element project = parse(repoRoot().resolve("repository-rcp").resolve("pom.xml"));
        List<Map<String, String>> environments = new ArrayList<>();
        for (Element environment : descendants(project, "environment")) {
            Map<String, String> triple = new TreeMap<>();
            for (Element part : children(environment, null)) {
                triple.put(part.getTagName(), text(part));
            }
            if (triple.keySet().containsAll(List.of("os", "ws", "arch"))) {
                environments.add(triple);
            }
        }
        return environments;
    }

    /** The fragment a build on {@code platform} would get: the matching profile, else the default. */
    private static Optional<String> selectedFragment(List<FragmentSource> sources, Platform platform) {
        return sources.stream().filter(s -> !s.isDefault())
                .filter(s -> activationMatches(s.osConditions(), platform))
                .map(FragmentSource::fragment)
                .findFirst()
                .or(() -> sources.stream().filter(FragmentSource::isDefault)
                        .map(FragmentSource::fragment).findFirst());
    }

    /**
     * Maven's {@code <os>} activation, for the three conditions this project uses. See
     * {@link #everyActivationIsOneThisTestCanModel()} for what keeps this honest about the rest.
     */
    private static boolean activationMatches(Map<String, String> conditions, Platform platform) {
        if (conditions.isEmpty()) {
            return false;
        }
        String name = platform.osName().toLowerCase(Locale.ROOT);
        String arch = platform.osArch().toLowerCase(Locale.ROOT);
        for (Map.Entry<String, String> condition : conditions.entrySet()) {
            String wanted = condition.getValue().toLowerCase(Locale.ROOT);
            boolean ok = switch (condition.getKey()) {
                case "family" -> switch (wanted) {
                    case "windows" -> name.contains("windows");
                    case "mac" -> name.contains("mac");
                    case "unix" -> !name.contains("windows");
                    default -> false;
                };
                case "name" -> name.equals(wanted);
                case "arch" -> arch.equals(wanted);
                default -> false;
            };
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /** Which OS a profile's activation is about, as the family names this file understands. */
    private static String osTokenOf(FragmentSource source) {
        String family = source.osConditions().getOrDefault("family", "");
        if (!family.isEmpty()) {
            return family.toLowerCase(Locale.ROOT);
        }
        String name = source.osConditions().getOrDefault("name", "").toLowerCase(Locale.ROOT);
        return name.equals("linux") ? "linux" : name;
    }

    /** Every platform worth asking about: the Tycho environments plus each profile's own stated one. */
    private static List<Platform> platformsWorthAsking(List<FragmentSource> sources) throws Exception {
        TreeSet<String> seen = new TreeSet<>();
        List<Platform> platforms = new ArrayList<>();
        for (Map<String, String> environment : tychoEnvironments()) {
            Platform platform = platformOf(environment);
            if (seen.add(platform.toString())) {
                platforms.add(platform);
            }
        }
        for (FragmentSource source : sources) {
            String arch = source.osConditions().get("arch");
            if (arch == null) {
                continue;
            }
            String name = switch (osTokenOf(source)) {
                case "windows" -> "Windows 10";
                case "mac" -> "Mac OS X";
                default -> "Linux";
            };
            Platform platform = new Platform(name, arch);
            if (seen.add(platform.toString())) {
                platforms.add(platform);
            }
        }
        return platforms;
    }

    /** A Tycho environment as a machine, via {@link #JDK_ARCH}. */
    private static Platform platformOf(Map<String, String> environment) {
        String os = environment.get("os");
        String key = os + ":" + environment.get("arch");
        String arch = JDK_ARCH.get(key);
        if (arch == null) {
            throw new IllegalStateException("the RCP tree declares a Tycho environment this test has no "
                    + "os.arch for: " + key + ". Tycho and the JDK spell architectures differently (Tycho's "
                    + "x86_64 is the JDK's amd64 on Windows and Linux), so the mapping is stated in JDK_ARCH "
                    + "and a new platform has to be added to it rather than guessed at");
        }
        return new Platform(switch (os) {
            case "win32" -> "Windows 10";
            case "macosx" -> "Mac OS X";
            case "linux" -> "Linux";
            default -> throw new IllegalStateException("unknown Tycho os: " + os);
        }, arch);
    }

    private static Optional<String> property(String name) throws Exception {
        return child(parse(repoRoot().resolve("pom.xml")), "properties")
                .flatMap(p -> child(p, name)).map(TheSwtFragmentIsChosenPerPlatformTest::text);
    }

    // --- the smallest DOM helpers that make the above readable ----------------------------------------------------

    private static Element parse(Path pom) throws IOException, SAXException, ParserConfigurationException {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(false);
        try (var in = Files.newInputStream(pom)) {
            return factory.newDocumentBuilder().parse(in).getDocumentElement();
        }
    }

    private static Optional<Element> child(Element parent, String tag) {
        return children(parent, tag).stream().findFirst();
    }

    /** Direct element children of {@code parent}; {@code tag} of {@code null} means all of them. */
    private static List<Element> children(Element parent, String tag) {
        List<Element> found = new ArrayList<>();
        if (parent == null) {
            return found;
        }
        NodeList nodes = parent.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            Node node = nodes.item(i);
            if (node instanceof Element element && (tag == null || tag.equals(element.getTagName()))) {
                found.add(element);
            }
        }
        return found;
    }

    private static List<Element> descendants(Element from, String tag) {
        List<Element> found = new ArrayList<>();
        NodeList nodes = from.getElementsByTagName(tag);
        for (int i = 0; i < nodes.getLength(); i++) {
            found.add((Element) nodes.item(i));
        }
        return found;
    }

    private static String text(Element element) {
        return element.getTextContent().strip();
    }

    private static Path repoRoot() {
        Path here = Path.of("").toAbsolutePath();
        return here.getFileName().toString().equals("repository-integration-tests") ? here.getParent() : here;
    }
}
