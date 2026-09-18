package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every relative link in the documentation must resolve, and every Prometheus alert must be documented.
 *
 * <p>Both guard the same failure: a document that is confidently wrong in a way nothing detects. The audit
 * sweep found <b>60 broken links</b> across the operator docs, 51 of them pointing at
 * {@code ../src/main/java/…} — a path that stopped existing at the multi-module split and took the whole
 * operator-documentation set with it. That is the same fossil as {@code deploy/Dockerfile}'s
 * {@code COPY src ./src}: one refactor, many artifacts, and only the one that gets executed ever complains.
 * Prose has no failing build, so this is it.
 *
 * <p>The alert check exists because two of the three undocumented rules were {@code severity: page} with
 * {@code for: 0m} — an operator could be woken by an alert their runbook had never heard of.
 *
 * <p><b>Both gaps this test used to have were in its <em>scope</em>, not its logic</b> — the same shape as the
 * two scope errors already recorded in the audit ledger. It walked {@code docs/} and the two root documents, so
 * the module {@code README.md}s were never link-checked; and it read Markdown, so the <b>38 documentation paths
 * cited from Java source</b> — the {@code docs/design/…} references that package javadoc uses to point a reader
 * at the design note behind a package — were checked by nothing at all. Both sets happened to be clean when the
 * scope was widened. That is the argument for widening it, not against: they were clean unobserved, and would
 * have stayed unobserved when they stopped being.
 *
 * <p><b>Two of the four tests here check a set, not a claim</b>, and that difference is the whole lesson of the
 * sweep. Asking whether each link resolves can only ever find a row that points at nothing; it cannot find the
 * page or note that no row points at, because nothing in the document says it should exist. Both index guards
 * therefore enumerate the directory and subtract, which is the only direction that finds an omission.
 */
@Tag("docs")
class DocLinksTest {

    /** Link targets that are deliberately not files in this repo. */
    private static final Pattern EXTERNAL = Pattern.compile("^(https?:|mailto:|#).*");

    private static final Pattern MD_LINK = Pattern.compile("\\]\\(([^)\\s]+)\\)");

    /**
     * A link to a file in the same folder — no path, so a reference to another folder's file does not match, and
     * a trailing {@code #anchor} is allowed because a row may point into a section.
     */
    private static final Pattern LOCAL_TARGET =
            Pattern.compile("\\(([A-Za-z0-9][A-Za-z0-9._-]*\\.[a-z]{2,4})(?:#[^)\\s]*)?\\)");

    /** A block or line comment — where a citation lives. A path in a string literal is data, not a claim. */
    private static final Pattern COMMENT = Pattern.compile("/\\*.*?\\*/|//[^\\n]*", Pattern.DOTALL);

    private static final Pattern DOC_PATH =
            Pattern.compile("\\b(docs/[A-Za-z0-9_./-]+\\.(?:md|html|yaml|json|png|svg))");

    private static final List<String> SOURCE_SUFFIXES = List.of(".java", ".ts", ".tsx", ".js", ".mjs");

    private static final List<String> NOT_SOURCE = List.of(
            "/target/", "/node_modules/", "/dist/", "/build/", "/installers/",
            // Staged build output: a content-hashed bundle, minified onto one line, where "//" inside every
            // https:// URL reads as a line comment. Its docs/ path belongs to a vendored library, not to us.
            "/resources/ui/assets/");

    @Test void everyRelativeLinkInTheDocsResolves() {
        List<String> broken = new ArrayList<>();
        for (Path doc : documents()) {
            Path base = doc.getParent();
            String text = read(doc);
            Matcher m = MD_LINK.matcher(text);
            while (m.find()) {
                String target = m.group(1);
                if (EXTERNAL.matcher(target).matches()) {
                    continue;
                }
                String path = target.split("#")[0];
                if (path.isEmpty()) {
                    continue;  // a pure fragment — the anchor half is checked by everyAnchorResolves()
                }
                if (!Files.exists(base.resolve(path).normalize())) {
                    broken.add(repoRoot().relativize(doc) + " -> " + target);
                }
            }
        }
        assertTrue(broken.isEmpty(),
                broken.size() + " documentation link(s) point at something that does not exist. A link that "
                        + "404s is a claim the reader cannot check, and nothing else in the build notices:\n  "
                        + String.join("\n  ", broken));
    }

    /**
     * Every {@code #anchor} in the documentation must resolve to a heading in the document it points into.
     *
     * <p>This gap was in the guard's <b>scope</b> for the third time, and in the most literal way: the link check
     * above split each target at the {@code #} and threw the fragment away, with a comment saying the anchor was
     * "checked by the anchor rules of whoever renders it". Nobody renders these to a failing build. Behind that one
     * line, five anchors had rotted across a corpus this repository's audit ledger describes as fully audited and
     * guarded — including two in the ledger's own status block, one of which named an item that had since been
     * resolved and renamed.
     *
     * <p>All five had a cause worth naming, because none is a typo:
     * <ul>
     *   <li><b>A heading gained a qualifier.</b> {@code ### 13.5 Operation-history migration (full-fidelity)} was
     *       annotated {@code — *designed, not built*} — by the very fix that recorded it as unbuilt — and every
     *       link to it broke.</li>
     *   <li><b>A heading was renamed.</b> An {@code Owed:} section became {@code Resolved:}, which is what
     *       resolving it looks like, and the two links naming the old title kept pointing at nothing.</li>
     *   <li><b>The target never existed.</b> A note says "see The modifiers below" and there is no such
     *       heading — the table it means lives under a differently-named section.</li>
     * </ul>
     *
     * <p>The first two are the ledger's recurring finding in a new place: <b>a link is a claim about a document's
     * own structure, and editing a heading is exactly the edit that invalidates it</b>. A rename is not a
     * typographic accident, which is why spelling-based review never catches this and a resolver always does.
     *
     * <p>Explicit {@code <a id="…">} anchors count as targets, because two of them exist and were planted
     * deliberately to give a dash-qualified heading a stable short name. Finding them is also why this check
     * reports five defects rather than seven: the first pass flagged those two, and reading the file rather than
     * trusting the scan is what removed them.
     */
    @Test void everyAnchorResolves() {
        Map<Path, Set<String>> anchors = new LinkedHashMap<>();
        for (Path doc : documents()) {
            anchors.put(doc.normalize(), anchorsIn(read(doc)));
        }
        List<String> broken = new ArrayList<>();
        for (Path doc : documents()) {
            Matcher m = ANCHOR_LINK.matcher(read(doc));
            while (m.find()) {
                String path = m.group(1);
                Path target = (path.isEmpty() ? doc : doc.getParent().resolve(path)).normalize();
                Set<String> known = anchors.get(target);
                if (known == null) {
                    continue;  // not a document we index; the path half is covered by the link check above
                }
                if (!known.contains(m.group(2))) {
                    broken.add(repoRoot().relativize(doc) + " -> " + path + "#" + m.group(2));
                }
            }
        }
        assertTrue(broken.isEmpty(),
                broken.size() + " documentation anchor(s) resolve to no heading. An anchor breaks when a heading "
                        + "is renamed or gains a qualifier, which is a normal edit — so nothing but a resolver "
                        + "ever notices:\n  " + String.join("\n  ", broken));
    }

    /** A markdown link carrying a fragment: an optional relative path, then {@code #anchor}. */
    private static final Pattern ANCHOR_LINK = Pattern.compile("\\]\\(([^)\\s#]*)#([^)\\s]+)\\)");

    private static final Pattern HEADING = Pattern.compile("^#{1,6}\\s+(.*)$", Pattern.MULTILINE);

    private static final Pattern HTML_ANCHOR = Pattern.compile("<a\\s+(?:id|name)=\"([^\"]+)\"");

    /**
     * Every anchor a renderer would generate for one document: one per heading, plus any explicit
     * {@code <a id>}/{@code <a name>}. A repeated heading text gets GitHub's {@code -1}, {@code -2} suffixes.
     */
    private static Set<String> anchorsIn(String markdown) {
        Set<String> out = new LinkedHashSet<>();
        Map<String, Integer> seen = new LinkedHashMap<>();
        Matcher h = HEADING.matcher(markdown);
        while (h.find()) {
            String base = slug(h.group(1));
            int n = seen.merge(base, 1, Integer::sum) - 1;
            out.add(n == 0 ? base : base + "-" + n);
        }
        Matcher a = HTML_ANCHOR.matcher(markdown);
        while (a.find()) {
            out.add(a.group(1));
        }
        return out;
    }

    /**
     * GitHub's heading-to-anchor rule, as far as this corpus exercises it: lower-case, drop the emphasis and code
     * markers, reduce a link to its text, drop the remaining punctuation, and hyphenate the spaces. An em-dash is
     * punctuation surrounded by spaces, which is why it yields the doubled hyphen these anchors are full of.
     */
    private static String slug(String heading) {
        String s = heading.trim().toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[`*_]", "")
                .replaceAll("\\[([^\\]]*)\\]\\([^)]*\\)", "$1")
                .replaceAll("[^\\p{L}\\p{N}\\s-]", "")
                .trim();
        return s.replaceAll("\\s", "-");
    }

    /**
     * One document's claim to enumerate a directory: which files are members, and where they must be listed.
     *
     * @param directory folder, relative to the repo root, whose contents the claim is about
     * @param member    what counts as a member of the enumerated set
     * @param indexes   the document(s) that between them must list every member — more than one where an index
     *                  delegates a family to a sub-index instead of duplicating it
     * @param floor     the smallest plausible member count, so a walk that silently shrinks fails loudly
     * @param claim     the sentence in the document that this row holds to account
     */
    private record IndexClaim(String directory, Predicate<String> member, List<String> indexes, int floor,
                              String claim) { }

    private static final List<IndexClaim> INDEX_CLAIMS = List.of(
            new IndexClaim("docs", md().and(not("README.md")), List.of("README.md"), 20,
                    "docs/README.md: \"the map of the documentation … then the full index grouped by topic\""),
            new IndexClaim("docs/design", md().and(not("README.md")),
                    List.of("README.md", "vellum-rcp-index.md"), 40,
                    "docs/design/README.md: \"every note in this directory is listed here or, for the Workbench "
                            + "drill-downs, in vellum-rcp-index.md; checked both ways\""),
            new IndexClaim("docs/design", md().and(n -> n.startsWith("vellum-rcp-")).and(not("vellum-rcp-index.md")),
                    List.of("vellum-rcp-index.md"), 10,
                    "docs/design/vellum-rcp-index.md: \"Every vellum-rcp-*.md note in this directory is listed "
                            + "here, checked both ways\" — narrower than the claim above, and not implied by it"),
            new IndexClaim("docs/published", n -> n.endsWith(".html"), List.of("README.md"), 5,
                    "docs/published/README.md, the only route to pages that have no Markdown source"),
            new IndexClaim("docs/diagrams", n -> n.endsWith(".svg"), List.of("README.md"), 30,
                    "docs/README.md: \"[diagrams/README.md] Every rendered diagram with its source .mmd\""));

    /**
     * Every document that claims to enumerate a directory must actually enumerate it.
     *
     * <p>This is the one lesson the audit sweep reached from four directions, and it is worth stating as a rule
     * rather than as five tests. <b>A document that claims to be exhaustive is making an assertion about a set,
     * and only a set comparison can check it.</b> Every other guard here checks the rows that are <em>present</em>:
     * a row pointing at a deleted file fails {@link #everyRelativeLinkInTheDocsResolves}, so an index can only ever
     * drift in the one direction a reader cannot detect — toward being incomplete, because a list gives no sign of
     * what it omits.
     *
     * <p>Two of these five were guarded when this test was written, one was clean but unguarded, one made a claim
     * narrower than the guard above it, and <b>one was wrong</b>: {@code docs/README.md} called itself the full
     * index while omitting three of its twenty-five documents, {@code authentication-and-access-control.md} among
     * them. Two of the three had exactly one inbound link anywhere in the repository.
     *
     * <p>Only bare {@code (name.ext)} links count and only members are collected, so a reference out of the folder
     * ({@code ../adr/…}) or to a non-member ({@code rubric.schema.json}) is not this index's to list.
     */
    @Test void everyIndexListsExactlyWhatItClaimsTo() {
        for (IndexClaim c : INDEX_CLAIMS) {
            Path dir = repoRoot().resolve(c.directory());
            Set<String> onDisk = new TreeSet<>();
            try (Stream<Path> files = Files.list(dir)) {
                files.map(p -> p.getFileName().toString()).filter(c.member()).forEach(onDisk::add);
            } catch (IOException e) {
                throw new UncheckedIOException("cannot list " + c.directory(), e);
            }
            assertTrue(onDisk.size() >= c.floor(),
                    c.directory() + ": expected at least " + c.floor() + " members, found " + onDisk.size()
                            + ". If the layout changed, widen this row — a shrinking set makes it pass on less.");

            Set<String> listed = new TreeSet<>();
            for (String index : c.indexes()) {
                Matcher m = LOCAL_TARGET.matcher(read(dir.resolve(index)));
                while (m.find()) {
                    listed.add(m.group(1));
                }
            }
            // Filter by membership, not by what is on disk: a row naming a member that no longer exists must
            // survive to fail the comparison below. Filtering against onDisk would quietly discard exactly that.
            listed.removeIf(n -> !c.member().test(n));
            assertEquals(onDisk, listed,
                    // Two rows can share a directory (the design folder is claimed whole, and its Workbench
                    // family again by a sub-index), so the indexes must be named or the failure is ambiguous.
                    c.indexes() + " in " + c.directory() + "/ must list every member and no others."
                            + "\n  The claim being held to account — " + c.claim()
                            + "\n  An unlisted file is written and unreachable, and nothing else notices: a reader "
                            + "cannot detect an omission from a list.");
        }
    }

    private static Predicate<String> md() {
        return n -> n.endsWith(".md");
    }

    private static Predicate<String> not(String name) {
        return n -> !n.equals(name);
    }

    /**
     * Package javadoc points a reader at the design note behind the package — {@code docs/design/…}, written in
     * {@code @code} because a path is not a type. Nothing checked those until now: the Markdown link check above
     * never opens a {@code .java} file, so these citations sat in the gap between two formats, exactly like the
     * rendered HTML twins did.
     *
     * <p>Only comments are scanned. A {@code docs/} path in a <em>string literal</em> is data, not a claim —
     * {@code RenderedTwinsTest} deliberately names a note that does not exist, to prove it reports a vanished
     * source rather than passing silently. Scanning comments keeps that fixture meaningful without an exemption.
     */
    @Test void everyDocumentationPathCitedFromSourceResolves() {
        List<String> broken = new ArrayList<>();
        int cited = 0;
        for (Path source : sources()) {
            Matcher comments = COMMENT.matcher(read(source));
            while (comments.find()) {
                Matcher paths = DOC_PATH.matcher(comments.group());
                while (paths.find()) {
                    cited++;
                    if (!Files.exists(repoRoot().resolve(paths.group(1)))) {
                        broken.add(repoRoot().relativize(source) + " cites " + paths.group(1));
                    }
                }
            }
        }
        assertTrue(cited > 20, "expected the source to cite the design notes, found " + cited + " citation(s)");
        assertTrue(broken.isEmpty(),
                broken.size() + " documentation path(s) cited from source point at nothing. A javadoc citation "
                        + "is a link a reader follows and no compiler checks:\n  " + String.join("\n  ", broken));
    }

    /**
     * A rule that can wake someone must be in the document they read at 3am. The two security rules page on
     * the first evaluation ({@code for: 0m}), so an undocumented one is the worst case, not the mildest.
     */
    @Test void everyPrometheusAlertIsDocumented() {
        Path rules = repoRoot().resolve("deploy/observability/prometheus-alerts.yml");
        assertTrue(Files.exists(rules), "the alert rules must exist: " + rules);
        String runbook = read(repoRoot().resolve("docs/slos-and-alerting.md"));

        Set<String> declared = new LinkedHashSet<>();
        Matcher m = Pattern.compile("(?m)^\\s*-?\\s*alert:\\s*(\\S+)").matcher(read(rules));
        while (m.find()) {
            declared.add(m.group(1));
        }
        assertTrue(declared.size() >= 5, "expected the alert rules to declare several alerts, found " + declared);

        List<String> undocumented = declared.stream().filter(a -> !runbook.contains(a)).sorted().toList();
        assertTrue(undocumented.isEmpty(),
                "these alerts fire but docs/slos-and-alerting.md never names them, so an operator paged by one "
                        + "has nothing to read: " + undocumented);
    }

    // ---- the filesystem -----------------------------------------------------------------------------------------

    /**
     * The documentation set: everything under {@code docs/}, the two documents a reader sees first, and every
     * module {@code README.md}. The module READMEs were audited by hand and then left out of this walk — a set
     * that is checked by inspection once is a set that drifts afterwards.
     */
    private static List<Path> documents() {
        List<Path> docs = new ArrayList<>();
        try (Stream<Path> tree = Files.walk(repoRoot().resolve("docs"))) {
            tree.filter(p -> p.getFileName().toString().endsWith(".md")).sorted().forEach(docs::add);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot walk docs/", e);
        }
        assertUnderDocsIsIntact(docs);
        docs.add(repoRoot().resolve("README.md"));
        docs.add(repoRoot().resolve("IMPLEMENTATION.md"));
        docs.addAll(moduleReadmes());
        return docs;
    }

    /**
     * The {@code docs/} half of the corpus, asserted non-trivial where it is walked.
     *
     * <p>Proven necessary. {@link #moduleReadmes()} has carried a floor since it was added, and that floor made
     * this walk <em>look</em> guarded — the document list could never reach zero, so no check here could be
     * caught passing on nothing. But the module READMEs are a dozen files and {@code docs/} is a hundred, and
     * the defect these checks exist for lived entirely in the hundred: 60 broken links and 5 rotted anchors,
     * every one of them under {@code docs/}. Narrowing this filter to a suffix no file has left the class
     * passing <b>5/5</b> — a green describing a corpus that had lost 90% of itself and all of its history.
     *
     * <p>So the lesson is narrower than "add a floor": <b>a floor over an aggregate does not guard the parts.</b>
     * Each independently-walked half needs its own, and the named documents below are the half a padded corpus
     * cannot satisfy — they are the two the audit sweep actually found defects in.
     */
    private static void assertUnderDocsIsIntact(List<Path> docs) {
        assertTrue(docs.size() >= 80,
                "only " + docs.size() + " document(s) found under docs/ (expected at least 80; there were 103 "
                        + "when this floor was written). Documents are added, not deleted, so a shrinking walk "
                        + "means discovery has broken — and a link checker with no links passes.");
        Set<String> found = new TreeSet<>();
        // Spelled with '/' before it meets the literals below, which can only be written one way.
        docs.forEach(p -> found.add(RepoPaths.slashed(repoRoot().relativize(p))));
        for (String required : List.of("docs/design/README.md", "docs/EMFStore-NG-Specification.md")) {
            assertTrue(found.contains(required),
                    "the docs/ walk did not find " + required + ". Either it moved — in which case say so here — "
                            + "or the walk is no longer reaching the directory these checks were written for.");
        }
    }

    /** Every {@code README.md} outside {@code docs/} — the module-level documentation, one per module. */
    private static List<Path> moduleReadmes() {
        List<Path> readmes = new ArrayList<>();
        try (Stream<Path> tree = Files.walk(repoRoot(), 3)) {
            tree.filter(p -> p.getFileName().toString().equals("README.md"))
                    .filter(p -> !p.getParent().equals(repoRoot()))
                    .filter(DocLinksTest::isOurs)
                    .filter(p -> !repoRoot().relativize(p).startsWith("docs"))
                    .sorted()
                    .forEach(readmes::add);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot walk the modules", e);
        }
        assertTrue(readmes.size() >= 10,
                "expected a README in most modules, found " + readmes.size() + ". If the layout changed, widen "
                        + "this walk — a shrinking document set makes this whole test pass on less.");
        return readmes;
    }

    /** Hand-written source, as opposed to build output, dependencies or a packaged bundle. */
    private static boolean isOurs(Path p) {
        String s = p.toString();
        return NOT_SOURCE.stream().noneMatch(s::contains);
    }

    private static List<Path> sources() {
        List<Path> sources = new ArrayList<>();
        try (Stream<Path> tree = Files.walk(repoRoot())) {
            tree.filter(Files::isRegularFile)
                    .filter(DocLinksTest::isOurs)
                    .filter(p -> SOURCE_SUFFIXES.stream().anyMatch(p.getFileName().toString()::endsWith))
                    .sorted()
                    .forEach(sources::add);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot walk the source tree", e);
        }
        assertTrue(sources.size() > 500, "expected to find the source tree, found " + sources.size());
        return sources;
    }

    private static Path repoRoot() {
        try {
            // …/repository-integration-tests/target/test-classes → the repo root is three parents up.
            Path testClasses = Path.of(
                    DocLinksTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return testClasses.getParent().getParent().getParent();
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException("cannot locate the test-classes directory", e);
        }
    }

    private static String read(Path p) {
        try {
            return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + p, e);
        }
    }
}
