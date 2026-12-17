package com.humanfactor.emf.repository.it.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.buildscan.CompiledOutput;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
            "repository-core",
            "repository-client",
            "repository-clientkit",
            "repository-clientkit-emf",
            "repository-rcp/com.vellum.rcp.ui",
            // The eight libraries the root POM's `central` profile publishes to Maven Central and nothing above
            // pinned. Pinned by the owner's decision when Central publishing arrived (ledger, 2026-12-17): a
            // version on Central can never be withdrawn, so a break in one should be a diff somebody read.
            "repository-h2",
            "repository-emf",
            "repository-transport-hessian",
            "repository-clientkit-jsonld",
            "repository-clientkit-testkit",
            "repository-cli",
            "repository-clientkit-cli",
            "vellum-sdk-emf-swt-editor");

    /**
     * The surfaces this project has told adopters are <b>stable</b>, which is a strictly stronger claim than
     * being pinned.
     *
     * <p>Pinned means <i>a change is visible</i>: {@code published-api.txt} is regenerated and its diff is in
     * the commit. Stable means <i>a change in one direction is not allowed</i>, and a regenerated file cannot
     * say that — re-baselining is the same gesture whether you added a method or deleted one. So the promise
     * lives in a second file that no generator writes, {@code published-api-promise.txt}, and
     * {@link #nothingThePromisedSurfaceStatesHasBeenTakenAway} requires everything in it to still be
     * published. Withdrawing the promise then means editing that file by hand, which is a visibly different
     * act from copying a dump over.
     *
     * <p>{@code com.vellum.ui.host} and not the other two: it was carved out of the client kit's package
     * <em>for</em> an external consumer who could not adopt it otherwise (ADR&nbsp;0020 step 6), it is three
     * types and seven members over nothing but {@code java.util.function}, and its shape has not moved since
     * {@code UiExecutor} was written in August. The kit grew three tiers in the month this was decided and the
     * build-scan library's consumers are opt-in and can pin a version; neither is promised.
     */
    private static final List<String> STABLE = List.of("com.vellum.ui.host");

    /** A module that ships its sources to adopters and whose signatures are deliberately not pinned. */
    private record Unpinned(String module, String why) { }

    private static final List<Unpinned> UNPINNED = List.of(
            new Unpinned("repository-clientkit-samples",
                    "the Gutenberg evaluation content. It ships sources because it exists to be read and copied, "
                            + "which is the opposite of a surface to keep stable — com.vellum.sdk.feature "
                            + "deliberately omits it for the same reason."),
            new Unpinned("repository-server",
                    "a client never links the server (ADR 0001), and no feature publishes it. It is on Maven "
                            + "Central because repository-h2, repository-emf, the Hessian transport and the CLI "
                            + "depend on it, and it ships sources for operators reading a stack trace, not for "
                            + "anybody compiling against it."),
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
     * <p>Far below the real figures — 701 public types and 4,624 members over 837 class files once the client
     * tiers were pinned — and guarding a zero rather than a number, for the reason
     * {@code NoCompiledClassOutlivesItsSourceTest} records at
     * length: the probe that preceded that guard reported a clean tree across 35 modules after walking no files
     * at all, and the only thing that would have caught it was a count of the thing being graded.
     *
     * <p><b>A global floor stopped being enough when the dump grew to seven modules, and that is the one thing
     * scale genuinely broke here.</b> At 33 types a floor of 20 meant "the scan reached something"; at 701 it
     * would mean six of the seven modules could come back empty and still clear it. So there is a per-module
     * floor as well, in {@link #theDumpFindsTheTypesAndMembersItIsSupposedTo} — every pinned module must
     * contribute at least one public type. These two numbers stay loose on purpose; the per-module check is
     * the one doing the work.
     */
    private static final int FEWEST_PLAUSIBLE_TYPES = 400;

    /** And a floor on the members, which catches a dump that found the classes and none of their signatures. */
    private static final int FEWEST_PLAUSIBLE_MEMBERS = 2500;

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

    private static final Path PROMISE =
            Path.of("src", "test", "resources", "published-api-promise.txt");

    /** The promise file's own marker, spelled differently on purpose: the two files are not interchangeable. */
    private static final String PROMISED_BELOW = "--- promised below this line ---";

    /**
     * Floors under the promise, because an emptied commitment is satisfied by anything.
     *
     * <p>This is the one anti-vacuity floor in this file that guards a <em>declaration</em> rather than a scan,
     * and it is the more important kind: a scan that goes blind is caught by the dump floors below, while a
     * promise file that somebody truncates to its header would make
     * {@link #nothingThePromisedSurfaceStatesHasBeenTakenAway} pass over nothing at all — a green test
     * reporting that a promise nobody made is being kept. The real figures are 4 types and 10 members.
     */
    private static final int FEWEST_PROMISED_TYPES = 4;

    private static final int FEWEST_PROMISED_MEMBERS = 10;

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
            throw new AssertionError(
                    "a signature this project publishes for third parties has changed. Nothing is wrong with "
                            + "that by itself — only com.vellum.ui.host is promised stable — but it must be a "
                            + "change somebody made on purpose, which is what the baseline is for.\n\n"
                            + classify(recorded, actual) + "\n"
                            + "  1. read the removals above first: a removed or renamed member, a narrowed "
                            + "parameter, a type that stopped being public. Those are what break a caller;\n"
                            + "  2. if any of them does, say so in the commit message, because an adopter reads "
                            + "that and not this file;\n"
                            + "  3. then see the whole dump and copy it over the baseline:\n"
                            + "       diff <repo>/" + Path.of("repository-integration-tests").resolve(BASELINE)
                            + " " + rejected + "\n"
                            + "       cp " + rejected + " <repo>/" + Path.of("repository-integration-tests")
                            .resolve(BASELINE) + "\n"
                            + "Copying without step 1 defeats the guard, which is the whole of it.");
        }
    }

    /**
     * What changed, as removals and counts rather than as two files side by side.
     *
     * <p><b>This is the part that keeps a 6,000-line baseline reviewable, and it is why the comparison does not
     * use {@code assertEquals}.</b> Handing JUnit two strings of that size produces a failure nobody reads,
     * which is precisely the objection this scope was expanded against: a diff too large to read is waved
     * through, and then the guard has cost seconds and bought nothing. So the message leads with the
     * <em>breaking</em> half — every removed type and every removed member, named — and reduces the additive
     * half to a count, because an addition cannot break a caller and a reviewer's attention is the scarce
     * thing.
     *
     * <p>Per module, so the first line of a failure says which surface moved before anybody reads a signature.
     */
    private static String classify(String recorded, String actual) {
        Map<String, Map<String, TreeSet<String>>> before = byModule(recorded);
        Map<String, Map<String, TreeSet<String>>> after = byModule(actual);
        StringBuilder report = new StringBuilder();
        TreeSet<String> modules = new TreeSet<>(before.keySet());
        modules.addAll(after.keySet());
        for (String module : modules) {
            Map<String, TreeSet<String>> was = before.getOrDefault(module, new TreeMap<>());
            Map<String, TreeSet<String>> now = after.getOrDefault(module, new TreeMap<>());
            List<String> removals = new ArrayList<>();
            int added = 0;
            for (String type : was.keySet()) {
                if (!now.containsKey(type)) {
                    removals.add("type GONE: " + type);
                    continue;
                }
                for (String member : was.get(type)) {
                    if (!now.get(type).contains(member)) {
                        removals.add("gone from " + type.replaceAll(" \\{$", "") + "\n        " + member);
                    }
                }
            }
            for (String type : now.keySet()) {
                if (!was.containsKey(type)) {
                    added++;
                    continue;
                }
                added += (int) now.get(type).stream().filter(m -> !was.get(type).contains(m)).count();
            }
            if (removals.isEmpty() && added == 0) {
                continue;
            }
            report.append("  ").append(module).append(": ").append(removals.size())
                    .append(" removal(s), ").append(added).append(" addition(s)\n");
            removals.forEach(removal -> report.append("      ").append(removal).append('\n'));
        }
        return report.isEmpty()
                ? "  the dumps differ without any type or member being added or removed — a formatting or "
                        + "ordering change, which still has to be re-baselined so the file stays the record\n"
                : report.toString();
    }

    /** The dump indexed module -> type -> members, which is what makes a per-module report possible. */
    private static Map<String, Map<String, TreeSet<String>>> byModule(String dump) {
        Map<String, Map<String, TreeSet<String>>> byModule = new TreeMap<>();
        StringBuilder section = new StringBuilder();
        String module = null;
        for (String line : dump.split("\n", -1)) {
            if (line.startsWith("=== ") && line.endsWith(" ===")) {
                if (module != null) {
                    byModule.put(module, signaturesByType(section.toString()));
                }
                module = line.substring(4, line.length() - 4).trim();
                section.setLength(0);
            } else {
                section.append(line).append('\n');
            }
        }
        if (module != null) {
            byModule.put(module, signaturesByType(section.toString()));
        }
        return byModule;
    }

    /**
     * <b>Nothing {@code com.vellum.ui.host} promised has been taken away.</b> The promise is kept or the commit
     * that withdraws it says so in the one file a generator never rewrites.
     *
     * <p>A <em>subset</em> rather than an equality, and that asymmetry is the promise: adding a type or a
     * member is allowed and arrives here as nothing at all, while removing one, renaming it, narrowing a
     * parameter or un-publicising it leaves a promised line with nothing published to match it. The exported
     * package's {@code 1.0.0} is the same claim stated where an adopter's resolver reads it — see this
     * module's bnd block for why the package version is not the bundle's.
     *
     * <p>Members are compared <b>per type and as whole lines</b>, so a changed parameter type is a removal of
     * the line that was promised and not a near-match that anything tries to reconcile. {@code javap}'s
     * rendering is the shared spelling on both sides: the promise file was seeded from the same dump, which is
     * what keeps this from being a comparison between two formats.
     */
    @Test
    void nothingThePromisedSurfaceStatesHasBeenTakenAway() throws IOException, InterruptedException {
        CompiledOutput.requireFresh(repoRoot(), STABLE.stream().map(repoRoot()::resolve).toList(),
                SerializableScan.REBUILD);

        Map<String, TreeSet<String>> promised = signaturesByType(promisedText());
        int members = promised.values().stream().mapToInt(TreeSet::size).sum();
        assertTrue(promised.size() >= FEWEST_PROMISED_TYPES && members >= FEWEST_PROMISED_MEMBERS,
                "the promise file declares " + promised.size() + " type(s) and " + members + " member(s), under "
                        + "the floors of " + FEWEST_PROMISED_TYPES + " and " + FEWEST_PROMISED_MEMBERS + ". An "
                        + "emptied commitment is satisfied by anything, so this check would pass while "
                        + "reporting that a promise nobody made is being kept");

        Map<String, TreeSet<String>> published = new TreeMap<>();
        for (String module : STABLE) {
            publicTypesOf(repoRoot().resolve(module).resolve("target").resolve("classes"))
                    .forEach(block -> addBlock(published, block));
        }

        List<String> withdrawn = new ArrayList<>();
        promised.forEach((type, signatures) -> {
            TreeSet<String> now = published.get(type);
            if (now == null) {
                withdrawn.add(type + " — the whole type is gone from the published surface");
                return;
            }
            signatures.stream().filter(signature -> !now.contains(signature))
                    .forEach(signature -> withdrawn.add(type + "\n      promised: " + signature));
        });

        assertEquals(List.of(), withdrawn,
                "this project has told adopters com.vellum.ui.host is API-stable, and the build no longer "
                        + "publishes something that file promises. That is a breaking change to a package "
                        + "whose exported version says it will not break.\n"
                        + "  If the removal is wrong, put the member back.\n"
                        + "  If it is deliberate, the promise is being withdrawn and three things move in the "
                        + "same commit: say so in the commit message, move -exportcontents to version 2.0.0 in "
                        + "com.vellum.ui.host/pom.xml so an adopter stops resolving rather than failing at the "
                        + "call, and edit published-api-promise.txt.\n"
                        + "  Editing the promise file alone is the one path that leaves an adopter worse off "
                        + "than no promise at all.\nWithdrawn:\n    " + String.join("\n    ", withdrawn));
    }

    /**
     * The promise file names only surfaces this test treats as stable, and names all of them.
     *
     * <p>An equality rather than a containment, in both directions, because each direction fails differently.
     * A module promised here and absent from {@link #STABLE} is a commitment nothing enforces — the file would
     * read as a guarantee and no assertion would reach it. A module in {@code STABLE} and absent here has
     * nothing to keep, so the check above passes over an empty promise for it and says so to nobody.
     */
    @Test
    void thePromiseFileAndTheStableListNameTheSameSurfaces() throws IOException {
        TreeSet<String> declared = new TreeSet<>();
        for (String line : promisedText().split("\n")) {
            if (line.startsWith("=== ") && line.endsWith(" ===")) {
                declared.add(line.substring(4, line.length() - 4).trim());
            }
        }
        assertEquals(new TreeSet<>(STABLE), declared,
                "published-api-promise.txt and this test's STABLE list disagree about which surfaces are "
                        + "promised. A surface in the file only is a commitment nothing checks; one in the list "
                        + "only is a check with nothing to compare against.");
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

        Map<String, Map<String, TreeSet<String>>> perModule = byModule(actual);
        List<String> empty = PINNED.stream()
                .filter(module -> perModule.getOrDefault(module, new TreeMap<>()).isEmpty())
                .toList();
        assertEquals(List.of(), empty,
                "a pinned module contributed no public type at all, which the totals above cannot see: with "
                        + PINNED.size() + " modules in the dump the global floors are satisfied while one of "
                        + "them reads as empty, and an empty section matches an empty section in the baseline. "
                        + "That is the partial version of the same vacuous pass — either the module was not "
                        + "built, or its manifest stopped naming its exports: " + empty);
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
            for (String clause : topLevelClauses(line.substring("Export-Package:".length()))) {
                String pkg = clause.split(";")[0].trim();
                if (!pkg.isEmpty()) {
                    exported.add(pkg);
                }
            }
        }
        return exported;
    }

    /**
     * Splits an OSGi header on its clause commas, ignoring the ones inside a quoted directive.
     *
     * <p>Not fussiness: {@code uses:="a.b.c,a.b.d,a.b.e"} is a single directive with commas in it, and a naive
     * {@code split(",")} turns a long one into a crowd of invented package names. It reported <b>52</b>
     * exported packages for {@code repository-core}, which has <b>26</b>, and the junk was harmless only by
     * luck — a clause's first and last fragments carry a stray quote and match nothing, while the ones in the
     * middle come out clean and would admit a package the bundle does not export at all. That matters the day
     * a module exports selectively rather than by a {@code *} glob; it was found by pinning a tier whose
     * {@code uses} clauses are long enough for the two counts to disagree visibly.
     */
    private static List<String> topLevelClauses(String header) {
        List<String> clauses = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (char c : header.toCharArray()) {
            if (c == '"') {
                quoted = !quoted;
            }
            if (c == ',' && !quoted) {
                clauses.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        clauses.add(current.toString());
        return clauses;
    }

    /**
     * The lookup, run against a {@code bin} laid out each way, because the platform this would fail on is not
     * one this project's checks run on. Without this the Windows half is verified only by a Windows build.
     */
    @Test
    void javapIsFoundUnderEitherPlatformsName(@TempDir Path root) throws IOException {
        for (String name : List.of("javap", "javap.exe")) {
            Path bin = Files.createDirectories(root.resolve(name + "-only"));
            Path tool = Files.createFile(bin.resolve(name));
            assertTrue(tool.toFile().setExecutable(true), "could not mark " + tool + " executable");
            assertEquals(tool, javapIn(bin), "a bin holding only " + name + " must resolve to it");
        }
        Path empty = Files.createDirectories(root.resolve("neither"));
        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> javapIn(empty));
        assertTrue(refused.getMessage().contains("javap.exe"),
                "a refusal must name both spellings it looked for, so it cannot read as a broken JDK again: "
                        + refused.getMessage());
    }

    /** No batch over budget, nothing lost, nothing reordered — the property that makes batching invisible. */
    @Test
    void batchesStayUnderTheBudgetAndKeepEveryNameInOrder() {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            names.add(String.format("com.example.pkg%02d.Type%03d", i % 37, i));
        }
        List<List<String>> batches = batches(names, 200);
        assertTrue(batches.size() > 1, "a budget this small has to split 500 names, or this test proves nothing");
        for (List<String> batch : batches) {
            int length = batch.stream().mapToInt(n -> n.length() + 1).sum();
            assertTrue(length <= 200, "a batch of " + length + " characters is over the 200 budget: " + batch);
        }
        assertEquals(names, batches.stream().flatMap(List::stream).toList(),
                "the batches, concatenated, must be the input exactly");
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
        Path tool = javapIn(Path.of(System.getProperty("java.home"), "bin"));
        StringBuilder out = new StringBuilder();
        for (List<String> batch : batches(names, ARGV_BUDGET)) {
            List<String> command = new ArrayList<>(
                    List.of(tool.toString(), "-public", "-classpath", classes.toString()));
            command.addAll(batch);
            Process javap = new ProcessBuilder(command).redirectErrorStream(false).start();
            String stdout = new String(javap.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (javap.waitFor() != 0) {
                throw new IllegalStateException("javap refused to read " + classes + ": " + stdout);
            }
            out.append(stdout);
        }
        return out.toString();
    }

    /**
     * {@code javap} in {@code bin}, under either spelling of its name.
     *
     * <p><b>This looked only for {@code javap}, and so could never pass on Windows</b>, where the file is
     * {@code javap.exe}. Its failure message then said the JDK installation was incomplete, which was wrong in
     * a way that sent the reader to check their JDK, and the reader did: {@code javap.exe} was there. It is the
     * same family {@code windows-build.yml}'s header lists six of: right by construction on Linux, wrong by
     * construction on Windows, and invisible to every check that runs here. It shipped in {@code 7e938e12}
     * and was found by the first Windows run of this module after that.
     */
    static Path javapIn(Path bin) {
        List<Path> tried = new ArrayList<>();
        for (String name : List.of("javap", "javap.exe")) {
            Path tool = bin.resolve(name);
            if (Files.isRegularFile(tool) && Files.isExecutable(tool)) {
                return tool;
            }
            tried.add(tool);
        }
        throw new IllegalStateException("no javap in " + bin + " (looked for " + tried + "), so the published "
                + "signatures cannot be read. This test reads compiled output, so the JDK that built it is the JDK "
                + "running it, and that JDK's bin directory should hold javap under one of those names.");
    }

    /**
     * A ceiling on the class names in one {@code javap} command line, in characters.
     *
     * <p>Windows refuses a command line over 32,767 characters, and Linux's limit is three orders of magnitude
     * higher, so this is another check that is right here and wrong there. {@code repository-core}'s names
     * alone came to about 20,000 characters at the commit that added this, which is 61% of the Windows limit
     * before the path to {@code target/classes} is counted. 8,000 leaves room for that path and any JDK's
     * launcher overhead, and the extra processes cost a fraction of a second.
     */
    static final int ARGV_BUDGET = 8_000;

    /**
     * {@code names} in order, split so no batch's names add up to more than {@code budget} characters, counting
     * one separator each. javap prints one block per name in argument order, so the concatenated output of the
     * batches is the output of one call. {@link #thePublishedSignaturesAreExactlyTheOnesRecorded} is the check
     * of that, because {@code repository-core} spans several batches.
     */
    static List<List<String>> batches(Collection<String> names, int budget) {
        List<List<String>> batches = new ArrayList<>();
        List<String> current = new ArrayList<>();
        int length = 0;
        for (String name : names) {
            if (!current.isEmpty() && length + name.length() + 1 > budget) {
                batches.add(current);
                current = new ArrayList<>();
                length = 0;
            }
            current.add(name);
            length += name.length() + 1;
        }
        if (!current.isEmpty()) {
            batches.add(current);
        }
        return batches;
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
                if (pom.getParent().equals(root)) {
                    // The root declares a source plugin only in its `central` profile, which ships the sources of
                    // every module that profile publishes. So the candidates are those modules, not the root.
                    String central = centralProfileOf(text);
                    if (central != null && declaresPlugin(central, "<artifactId>maven-source-plugin</artifactId>")) {
                        modules.addAll(publishedToCentral(root, text, central));
                    }
                    text = text.replace(central == null ? "" : central, "");
                }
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

    /** The root POM's {@code central} profile, from its {@code <profile>} to its {@code </profile>}, or null. */
    private static String centralProfileOf(String rootPom) {
        int id = rootPom.indexOf("<id>central</id>");
        if (id < 0) {
            return null;
        }
        int start = rootPom.lastIndexOf("<profile>", id);
        int end = rootPom.indexOf("</profile>", id);
        return start < 0 || end < 0 ? null : rootPom.substring(start, end + "</profile>".length());
    }

    /**
     * The jar modules of the default reactor that the {@code central} profile publishes: every {@code <module>}
     * the root lists whose artifactId its {@code excludeArtifacts} does not name. POM-packaged modules carry no
     * sources, so they are not candidates.
     */
    private static List<String> publishedToCentral(Path root, String rootPom, String central) throws IOException {
        java.util.Set<String> excluded = new java.util.HashSet<>();
        java.util.regex.Matcher artifact = java.util.regex.Pattern.compile("<artifact>([^<]+)</artifact>")
                .matcher(central);
        while (artifact.find()) {
            excluded.add(artifact.group(1).trim());
        }
        String modulesBlock = rootPom.substring(rootPom.indexOf("<modules>"), rootPom.indexOf("</modules>"));
        java.util.regex.Matcher module = java.util.regex.Pattern.compile("<module>([^<]+)</module>")
                .matcher(modulesBlock.replaceAll("(?s)<!--.*?-->", ""));
        List<String> published = new ArrayList<>();
        while (module.find()) {
            String dir = module.group(1).trim();
            String pom = Files.readString(root.resolve(dir).resolve("pom.xml"), StandardCharsets.UTF_8);
            String own = pom.replaceAll("(?s)<parent>.*?</parent>", "");
            java.util.regex.Matcher id = java.util.regex.Pattern.compile("<artifactId>([^<]+)</artifactId>")
                    .matcher(own);
            String artifactId = id.find() ? id.group(1).trim() : dir;
            if (!excluded.contains(artifactId) && !own.contains("<packaging>pom</packaging>")) {
                published.add(dir);
            }
        }
        return published;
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

    /** The promise file's declarations, with its prose header dropped at its own marker. */
    private static String promisedText() throws IOException {
        Path file = resource(PROMISE);
        String text = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        int marker = text.indexOf(PROMISED_BELOW);
        if (marker < 0) {
            throw new IllegalStateException(file + " has lost its marker line (" + PROMISED_BELOW + "), so the "
                    + "promised signatures cannot be told from the paragraphs explaining them. Put it back; an "
                    + "unparseable commitment is one nothing can check.");
        }
        return text.substring(marker + PROMISED_BELOW.length()).replaceFirst("^\n", "");
    }

    /**
     * {@code javap} blocks indexed by declaring type, so a promise is compared per type rather than as one
     * flat set — a member that moved from one type to another has been taken away from the first.
     */
    private static Map<String, TreeSet<String>> signaturesByType(String blocks) {
        Map<String, TreeSet<String>> byType = new TreeMap<>();
        StringBuilder current = null;
        for (String line : blocks.split("\n")) {
            if (line.startsWith("=== ") || line.isBlank() || line.startsWith("#")) {
                continue;
            }
            if (!line.startsWith(" ") && line.endsWith("{")) {
                current = new StringBuilder(line);
                byType.computeIfAbsent(line, key -> new TreeSet<>());
            } else if (current != null && line.startsWith("  ")) {
                byType.get(current.toString()).add(line.trim());
            } else if (line.equals("}")) {
                current = null;
            }
        }
        return byType;
    }

    /** Folds one {@code javap} block into the per-type index, so both sides are read by one parser. */
    private static void addBlock(Map<String, TreeSet<String>> byType, String block) {
        signaturesByType(block).forEach((type, members) ->
                byType.computeIfAbsent(type, key -> new TreeSet<>()).addAll(members));
    }

    private static Path resource(Path relative) {
        Path here = Path.of("").toAbsolutePath();
        return here.getFileName().toString().equals("repository-integration-tests")
                ? here.resolve(relative)
                : here.resolve("repository-integration-tests").resolve(relative);
    }

    private static Path baselineFile() {
        return resource(BASELINE);
    }

    private static Path repoRoot() {
        Path here = Path.of("").toAbsolutePath();
        return here.getFileName().toString().equals("repository-integration-tests") ? here.getParent() : here;
    }
}
