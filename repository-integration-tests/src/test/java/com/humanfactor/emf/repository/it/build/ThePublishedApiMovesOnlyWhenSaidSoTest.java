package com.humanfactor.emf.repository.it.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.buildscan.CompiledOutput;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * <b>Every signature this project publishes for a third party is written down, so a breaking change is an edit
 * somebody made rather than a side effect of one.</b>
 *
 * <h2>The question this answers, which was open for five tiers</h2>
 * ADR&nbsp;0020 recorded one thing it did not decide: <i>whether the kit is API-stable</i> — *"an SDK bundle
 * invites dependents, and nothing here commits to keeping {@code BackgroundWork}'s four shapes or
 * {@code MergeActions}' two methods unchanged"*. The design ledger put the sharper half of it in one sentence:
 * **"and no check would notice a breaking change… which is honest and is not a mechanism."**
 *
 * <p>The answer taken is <b>not</b> that these surfaces are stable. It is that <b>no break ships silently</b>.
 * Removing a method, narrowing a parameter, un-publicising a class or dropping a type now changes
 * {@code published-api.txt}, and that diff is in the commit for a reviewer to agree with. Promising stability is
 * a different and later decision — it belongs to a release, and it cannot be taken back; this one can, and is
 * what the record actually asked for: *"that decision should be taken before the first external adopter, not
 * after."*
 *
 * <h2>Why three surfaces and not nine</h2>
 * The scope is a measurement rather than a preference. The three pinned modules hold <b>39 class files between
 * them</b>, 33 public types, and dump to about 230 lines. The client tiers an adopter installs beside them —
 * {@code -core}, {@code -client}, {@code -clientkit}, {@code -clientkit-emf} — hold <b>798</b>, and a baseline that size is a
 * file nobody reads the diff of, which is the rubber stamp this repository warns about wherever it keeps an
 * exemption list. They are ADR&nbsp;0011's surfaces and that record can take the same decision at whatever
 * granularity suits it; {@link #UNPINNED} says so per module rather than leaving the gap unstated.
 *
 * <h2>Why it reads the built classes and not the sources</h2>
 * Because the published signature is the one in the bytecode, and the two differ in ways that matter: a record's
 * accessors, an enum's {@code values()}, a bridge method, the erasure a caller actually links against. Reading
 * {@code target/classes} means this check is only as good as the build in front of it, which is exactly what
 * {@link CompiledOutput#requireFresh} is for and why it is called first.
 *
 * <p>The dump itself is {@code javap -public}, run out of the JDK that is running this test. Not a hand-rolled
 * formatter: this file would then be asserting that two of its own opinions about descriptors agree, and the
 * output a reviewer reads in a diff would be a format only this project uses.
 */
class ThePublishedApiMovesOnlyWhenSaidSoTest {

    /**
     * The modules whose published signatures are pinned, in the order the baseline writes them.
     *
     * <p>All three are in the <em>default</em> reactor, which is the property that keeps this guard in the
     * ordinary build rather than behind the Tycho profile — see {@link #UNPINNED} for the two SDK bundles that
     * are not, and what pinning them would cost.
     */
    private static final List<String> PINNED = List.of(
            "com.vellum.ui.host",
            "repository-buildscan",
            "repository-rcp/com.vellum.rcp.ui");

    /** A module that ships its sources to adopters and whose signatures are deliberately not pinned. */
    private record Unpinned(String module, String why) { }

    private static final List<Unpinned> UNPINNED = List.of(
            new Unpinned("repository-core",
                    "ADR 0011's surface, not ADR 0020's, and the one that decides the scope question: core, "
                            + "client, clientkit and clientkit-emf are 798 class files against the pinned three's "
                            + "39. A baseline that size is one whose diff gets waved through, which is worse than "
                            + "no baseline because it reads as a check. ADR 0011 can take this decision at a "
                            + "granularity that suits a surface that large — per package, or per published "
                            + "interface — and this entry is here so the gap is stated rather than implied."),
            new Unpinned("repository-client", "see repository-core: ADR 0011's surface and part of the same 798."),
            new Unpinned("repository-clientkit", "see repository-core: ADR 0011's surface and part of the same 798."),
            new Unpinned("repository-clientkit-emf",
                    "see repository-core: ADR 0011's surface and part of the same 798."),
            new Unpinned("repository-clientkit-samples",
                    "the Gutenberg evaluation content. It ships sources because it exists to be read and copied, "
                            + "which is the opposite of a surface to keep stable — com.vellum.sdk.feature "
                            + "deliberately omits it for the same reason."),
            new Unpinned("repository-server",
                    "a client never links the server (ADR 0001), and no feature publishes it. It ships sources "
                            + "for operators reading a stack trace, not for anybody compiling against it."),
            new Unpinned("repository-rcp/com.vellum.emf.ui",
                    "an eclipse-plugin, so its target/classes exists only after `-Ptycho verify`. Pinning it "
                            + "would move this guard out of the ordinary build and into the Tycho tier, where it "
                            + "costs minutes and a network — and a guard that cannot refuse before the expensive "
                            + "build is one that reports a break after it. It is the obvious next entry if "
                            + "anybody is willing to pay that."),
            new Unpinned("repository-rcp/com.vellum.rcp.platform",
                    "the same reason as com.vellum.emf.ui: Tycho-only output. Worth noting that this one reaches "
                            + "the candidate set through tycho-source-plugin rather than maven-source-plugin, "
                            + "which is why the derivation below reads both."),
            new Unpinned("repository-rcp/com.vellum.sdk.feature",
                    "a feature, not code. It declares tycho-source-plugin to build the SOURCE FEATURE that "
                            + "carries the other bundles' source bundles, so it has no signatures of its own."));

    /**
     * A floor on the dump, because a scan that reads nothing writes an empty baseline and then matches it.
     *
     * <p>Far below the real figures at the commit that added this — 33 public types and 181 members over 39
     * class files — and guarding a zero rather than a number, for the reason
     * {@code NoCompiledClassOutlivesItsSourceTest} records at
     * length: the probe that preceded that guard reported a clean tree across 35 modules after walking no files
     * at all, and the only thing that would have caught it was a count of the thing being graded.
     */
    private static final int FEWEST_PLAUSIBLE_TYPES = 20;

    /** And a floor on the members, which catches a dump that found the classes and none of their signatures. */
    private static final int FEWEST_PLAUSIBLE_MEMBERS = 90;

    /** A floor on the derivation below, which catches a pom scan that stopped matching. */
    private static final int FEWEST_PLAUSIBLE_SOURCE_SHIPPING_MODULES = 9;

    private static final Path BASELINE =
            Path.of("src", "test", "resources", "published-api.txt");

    /**
     * Splits the baseline's prose from its signatures.
     *
     * <p>The decision this guard enforces is written at the top of that file, where somebody reading a diff of
     * it will see it — and prose that a generator overwrites is prose nobody maintains, so the comparison
     * starts here. A missing marker is a failure rather than a fallback: the alternative is comparing a file
     * that begins with paragraphs against a dump that cannot contain any.
     */
    private static final String GENERATED_BELOW = "--- generated below this line ---";

    @Test
    void thePublishedSignaturesAreExactlyTheOnesRecorded() throws IOException, InterruptedException {
        CompiledOutput.requireFresh(repoRoot(), PINNED.stream().map(repoRoot()::resolve).toList(),
                SerializableScan.REBUILD);

        String file = Files.readString(baselineFile(), StandardCharsets.UTF_8);
        int marker = file.indexOf(GENERATED_BELOW);
        assertTrue(marker >= 0,
                "published-api.txt has lost its marker line (" + GENERATED_BELOW + "), so this check cannot "
                        + "tell the prose above it from the signatures below and would compare the whole file "
                        + "against a dump that never contains prose — every run would fail and none would mean "
                        + "anything");
        String recorded = file.substring(marker + GENERATED_BELOW.length()).replaceFirst("^\n", "");
        String actual = dump();
        if (!recorded.equals(actual)) {
            Path rejected = Path.of("target", "published-api.actual.txt").toAbsolutePath();
            Files.createDirectories(rejected.getParent());
            Files.writeString(rejected, actual, StandardCharsets.UTF_8);
            assertEquals(recorded, actual,
                    "a signature this project publishes for third parties has changed. Nothing is wrong with "
                            + "that by itself — these surfaces are not promised stable — but it must be a change "
                            + "somebody made on purpose, which is what this file is for.\n"
                            + "  1. read the diff above and decide whether it breaks a caller: a removed or "
                            + "renamed member, a narrowed parameter, a type that stopped being public;\n"
                            + "  2. if it does, say so in the commit message, because an adopter reads that and "
                            + "not this file;\n"
                            + "  3. then copy the recomputed dump over the baseline:\n"
                            + "       cp " + rejected + " <repo>/" + Path.of("repository-integration-tests")
                            .resolve(BASELINE) + "\n"
                            + "Copying without step 1 defeats the guard, which is the whole of it.");
        }
    }

    /**
     * Every module that ships its sources is pinned or carries a reason, so a new one cannot arrive unnoticed.
     *
     * <p>The candidate set is <b>derived from "this module publishes a source jar"</b>, which is the closest
     * thing in this build to a declaration that a module is meant for somebody outside it — {@code
     * SdkJarsAreBundlesTest} already argues that half: *"a bundle without a source jar beside it gives an
     * adopter a decompiler"*. Both spellings are read, because the plain-Maven modules use
     * {@code maven-source-plugin} and the Tycho bundles use {@code tycho-source-plugin}, and reading only the
     * first would have silently dropped two SDK bundles out of the question this test exists to answer.
     */
    @Test
    void everyModuleThatShipsItsSourcesIsPinnedOrExcused() throws IOException {
        List<String> shipping = modulesThatShipTheirSources();
        assertTrue(shipping.size() >= FEWEST_PLAUSIBLE_SOURCE_SHIPPING_MODULES,
                "found only " + shipping + " modules shipping a source jar, under the floor of "
                        + FEWEST_PLAUSIBLE_SOURCE_SHIPPING_MODULES + "; the pom scan has stopped matching and "
                        + "this check now agrees with any list at all");

        List<String> excused = UNPINNED.stream().map(Unpinned::module).toList();
        List<String> unaccounted = new ArrayList<>();
        for (String module : shipping) {
            if (!PINNED.contains(module) && !excused.contains(module)) {
                unaccounted.add(module);
            }
        }

        assertEquals(List.of(), unaccounted,
                "a module ships its sources to adopters and this file says nothing about its signatures — so it "
                        + "invites dependents and no check would notice a break in it, which is the exact gap "
                        + "ADR 0020 left open. Add it to PINNED (and re-baseline), or to UNPINNED with the "
                        + "reason it does not want pinning: " + unaccounted);
    }

    /**
     * An excuse decays one way: the module stops shipping sources, and then the entry is answering a question
     * nobody asks. The other direction — excused and pinned at once — is a contradiction rather than decay.
     */
    @Test
    void everyRecordedReasonStillNamesAModuleThatShipsSources() throws IOException {
        List<String> shipping = modulesThatShipTheirSources();
        List<String> stale = new ArrayList<>();
        for (Unpinned entry : UNPINNED) {
            if (!shipping.contains(entry.module())) {
                stale.add(entry.module() + " is excused from having its signatures pinned, but no longer ships a "
                        + "source jar, so nothing is inviting the dependents the excuse is about — drop the entry");
            }
            if (PINNED.contains(entry.module())) {
                stale.add(entry.module() + " is in PINNED and UNPINNED at once; its signatures are recorded, so "
                        + "the excuse is now false");
            }
            assertTrue(entry.why().length() > 60,
                    entry.module() + "'s reason is too short to be a reason. An exemption that does not argue "
                            + "for itself is a rubber stamp, and the next reader cannot tell whether it was "
                            + "ever true.");
        }
        assertTrue(stale.isEmpty(), String.join("\n  ", stale));
    }

    /**
     * The floor under the dump, in the shape this package keeps relearning: a {@code javap} that resolves no
     * class, or a block filter that keeps nothing, produces an empty string — and an empty string compared
     * against an empty baseline passes. Green because it saw nothing.
     */
    @Test
    void theDumpFindsTheTypesAndMembersItIsSupposedTo() throws IOException, InterruptedException {
        String actual = dump();
        long types = actual.lines().filter(line -> line.startsWith("public ")).count();
        long members = actual.lines().filter(line -> line.startsWith("  ")).count();

        assertTrue(types >= FEWEST_PLAUSIBLE_TYPES,
                "the dump found only " + types + " public type(s), under the floor of " + FEWEST_PLAUSIBLE_TYPES
                        + ". javap is resolving nothing or the block filter is keeping nothing, and an empty "
                        + "dump matches an empty baseline");
        assertTrue(members >= FEWEST_PLAUSIBLE_MEMBERS,
                "the dump found " + types + " type(s) and only " + members + " member(s), under the floor of "
                        + FEWEST_PLAUSIBLE_MEMBERS + ". The classes resolved and their signatures did not, which "
                        + "is the half of a breaking change this guard exists for");
    }

    // -------------------------------------------------------------------------------------------------------------

    /** The baseline, rendered: a header per module, then its public types as {@code javap -public} writes them. */
    private static String dump() throws IOException, InterruptedException {
        StringBuilder out = new StringBuilder();
        for (String module : PINNED) {
            Path classes = repoRoot().resolve(module).resolve("target").resolve("classes");
            List<String> types = publicTypesOf(classes);
            out.append("=== ").append(module).append(" ===\n");
            for (String block : types) {
                out.append(block).append('\n');
            }
        }
        return out.toString();
    }

    /**
     * {@code javap -public} over every class in {@code classes} that the bundle exports, keeping the blocks
     * whose own declaration is public.
     *
     * <p>Two filters, and each is load-bearing. <b>Exported packages</b>, because a public class in a package
     * the manifest does not export is not API and churning the baseline for it would train a reader to wave
     * the diff through. <b>A public declaration</b>, because {@code javap} prints a block for every name it is
     * given, so a package-private class and an anonymous {@code Foo$1} both arrive and neither is a signature
     * anybody can link against.
     */
    private static List<String> publicTypesOf(Path classes) throws IOException, InterruptedException {
        TreeSet<String> exported = exportedPackagesOf(classes);
        TreeSet<String> names = new TreeSet<>();
        try (Stream<Path> walk = Files.walk(classes)) {
            for (Path file : walk.filter(p -> p.getFileName().toString().endsWith(".class")).toList()) {
                String binary = classes.relativize(file).toString()
                        .replace('\\', '/')
                        .replaceAll("\\.class$", "")
                        .replace('/', '.');
                String pkg = binary.contains(".") ? binary.substring(0, binary.lastIndexOf('.')) : "";
                if (exported.isEmpty() || exported.contains(pkg)) {
                    names.add(binary);
                }
            }
        }
        if (names.isEmpty()) {
            return List.of();
        }
        return publicBlocks(javap(classes, names));
    }

    /**
     * The packages a bundle exports, read from the manifest bnd generated into the output directory.
     *
     * <p>An empty set means <em>no manifest</em>, which is {@code repository-buildscan}: it carries no bnd block
     * on purpose, so it has no Export-Package to read and every package in it is its surface. That is the right
     * answer rather than a fallback — a jar with no OSGi identity publishes whatever is public in it.
     */
    private static TreeSet<String> exportedPackagesOf(Path classes) throws IOException {
        Path manifest = classes.resolve("META-INF").resolve("MANIFEST.MF");
        TreeSet<String> exported = new TreeSet<>();
        if (!Files.exists(manifest)) {
            return exported;
        }
        String unfolded = Files.readString(manifest, StandardCharsets.UTF_8).replace("\r\n", "\n")
                .replace("\n ", "");
        for (String line : unfolded.split("\n")) {
            if (!line.startsWith("Export-Package:")) {
                continue;
            }
            for (String clause : line.substring("Export-Package:".length()).split(",")) {
                String pkg = clause.split(";")[0].trim();
                if (!pkg.isEmpty()) {
                    exported.add(pkg);
                }
            }
        }
        return exported;
    }

    /**
     * Runs the JDK's own {@code javap}, located beside the {@code java} that is running this test.
     *
     * <p>Not probed-and-skipped. This test reads {@code target/classes}, so a tree it can run against was
     * compiled by a JDK, and {@code javap} sits in that JDK's {@code bin}. A missing one is a broken
     * installation and says so, rather than turning into a green test that checked nothing — which is what an
     * assumption would buy here.
     */
    private static String javap(Path classes, TreeSet<String> names) throws IOException, InterruptedException {
        Path tool = Path.of(System.getProperty("java.home"), "bin", "javap");
        if (!Files.isExecutable(tool)) {
            throw new IllegalStateException("no javap at " + tool + ", so the published signatures cannot be "
                    + "read. This test reads compiled output, so the JDK that built it is the JDK running this "
                    + "— a missing javap means that installation is incomplete, not that this check is "
                    + "inapplicable.");
        }
        List<String> command = new ArrayList<>(List.of(tool.toString(), "-public", "-classpath", classes.toString()));
        command.addAll(names);
        Process javap = new ProcessBuilder(command).redirectErrorStream(false).start();
        String stdout = new String(javap.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (javap.waitFor() != 0) {
            throw new IllegalStateException("javap refused to read " + classes + ": " + stdout);
        }
        return stdout;
    }

    /**
     * The public declarations in {@code javap} output, as whole blocks.
     *
     * <p>{@code Compiled from "X.java"} is dropped: it is the source file name, which is not a signature, and
     * for a nested type it names the outer file — so keeping it would make the baseline churn on things a
     * caller cannot see.
     */
    private static List<String> publicBlocks(String javapOutput) {
        List<String> blocks = new ArrayList<>();
        StringBuilder current = null;
        for (String line : javapOutput.replace("\r\n", "\n").split("\n")) {
            String stripped = line.replaceAll("\\s+$", "");
            if (stripped.startsWith("Compiled from ")) {
                continue;
            }
            if (!stripped.startsWith(" ") && stripped.endsWith("{")) {
                current = stripped.startsWith("public ") ? new StringBuilder(stripped) : null;
            } else if (current != null) {
                current.append('\n').append(stripped);
                if (stripped.equals("}")) {
                    blocks.add(current.toString());
                    current = null;
                }
            }
        }
        return blocks;
    }

    /**
     * Every module declaring a source plugin where it will actually run.
     *
     * <p>The {@code pluginManagement} exclusion is the mistake {@code SdkJarsAreBundlesTest} documents having
     * made: a {@code <plugin>} that lands inside {@code <pluginManagement>} configures a version and runs
     * nothing, so the reactor parent would otherwise be reported as a module that ships its sources.
     */
    private static List<String> modulesThatShipTheirSources() throws IOException {
        Path root = repoRoot();
        TreeSet<String> modules = new TreeSet<>();
        try (Stream<Path> tree = Files.walk(root)) {
            for (Path pom : tree.filter(p -> p.getFileName().toString().equals("pom.xml"))
                    .filter(p -> !hasSegment(p, "target"))
                    .filter(p -> !hasSegment(p, "node_modules"))
                    .filter(p -> !hasSegment(p, "third-party"))
                    .toList()) {
                String text = Files.readString(pom, StandardCharsets.UTF_8);
                for (String plugin : List.of("<artifactId>maven-source-plugin</artifactId>",
                        "<artifactId>tycho-source-plugin</artifactId>")) {
                    if (declaresPlugin(text, plugin)) {
                        modules.add(slashed(root.relativize(pom.getParent())));
                    }
                }
            }
        }
        return new ArrayList<>(modules);
    }

    /** Whether {@code text} declares {@code plugin} outside {@code pluginManagement}. */
    private static boolean declaresPlugin(String text, String plugin) {
        int at = text.indexOf(plugin);
        while (at >= 0) {
            String before = text.substring(0, at);
            if (count(before, "<pluginManagement>") <= count(before, "</pluginManagement>")) {
                return true;
            }
            at = text.indexOf(plugin, at + plugin.length());
        }
        return false;
    }

    private static boolean hasSegment(Path path, String name) {
        for (Path segment : path) {
            if (segment.toString().equals(name)) {
                return true;
            }
        }
        return false;
    }

    /** A repo-relative path with forward slashes, so a failure message reads the same on every OS. */
    private static String slashed(Path relative) {
        return relative.toString().replace('\\', '/');
    }

    private static int count(String haystack, String needle) {
        int n = 0;
        for (int at = haystack.indexOf(needle); at >= 0; at = haystack.indexOf(needle, at + needle.length())) {
            n++;
        }
        return n;
    }

    private static Path baselineFile() {
        Path here = Path.of("").toAbsolutePath();
        return here.getFileName().toString().equals("repository-integration-tests")
                ? here.resolve(BASELINE)
                : here.resolve("repository-integration-tests").resolve(BASELINE);
    }

    private static Path repoRoot() {
        Path here = Path.of("").toAbsolutePath();
        return here.getFileName().toString().equals("repository-integration-tests") ? here.getParent() : here;
    }
}
