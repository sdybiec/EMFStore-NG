package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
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
class DocLinksTest {

    /** Link targets that are deliberately not files in this repo. */
    private static final Pattern EXTERNAL = Pattern.compile("^(https?:|mailto:|#).*");

    private static final Pattern MD_LINK = Pattern.compile("\\]\\(([^)\\s]+)\\)");

    /** A link to a page in the same folder — no path, so a reference to another folder's page does not match. */
    private static final Pattern LOCAL_PAGE = Pattern.compile("\\(([a-z0-9-]+\\.html)\\)");

    /** A link to a note in the same folder. Same rule as {@link #LOCAL_PAGE}: no path means no other folder. */
    private static final Pattern LOCAL_NOTE = Pattern.compile("\\(([a-z0-9][a-z0-9.-]*\\.md)\\)");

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
                    continue;  // a pure fragment, checked by the anchor rules of whoever renders it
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
     * {@code docs/published/} holds hand-authored HTML with no Markdown source, so its {@code README.md} is the
     * only way in — a page missing from it is a page nobody finds.
     *
     * <p>The index was already guarded in one direction and not the other, which is the asymmetry this sweep
     * keeps meeting. A row pointing at a deleted file fails {@link #everyRelativeLinkInTheDocsResolves} above;
     * <b>a new page nobody indexed failed nothing</b> — dropping an unindexed HTML file into the folder passed
     * every documentation guard silently. Checking that each present claim is true cannot find a missing one,
     * so this enumerates the directory and subtracts, the way {@code RenderedTwinsTest} already does for the
     * generated twins.
     *
     * <p>Only bare {@code (name.html)} links count. The README also references
     * {@code ../design/vellum-plain-swt.html} from its superseded-URL table, which is a page in another folder
     * and not this folder's to list.
     */
    @Test void thePublishedIndexListsExactlyThePagesInTheFolder() {
        Path published = repoRoot().resolve("docs/published");
        Set<String> onDisk = new TreeSet<>();
        try (Stream<Path> files = Files.list(published)) {
            files.map(p -> p.getFileName().toString())
                    .filter(n -> n.endsWith(".html"))
                    .forEach(onDisk::add);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot list docs/published", e);
        }
        assertTrue(onDisk.size() >= 5, "expected the published documents, found " + onDisk.size());

        Set<String> linked = new TreeSet<>();
        Matcher m = LOCAL_PAGE.matcher(read(published.resolve("README.md")));
        while (m.find()) {
            linked.add(m.group(1));
        }
        assertEquals(onDisk, linked,
                "docs/published/README.md must list every page in the folder and no others. These files are "
                        + "authored as HTML with no Markdown behind them, so this index is the only route to "
                        + "them — an unlisted one is published and unreachable.");
    }

    /**
     * {@code docs/design/README.md} opens by claiming to be a <em>live index</em> — "every note in this directory is
     * listed here or, for the Workbench drill-downs, in {@code vellum-rcp-index.md}; checked both ways as of the audit
     * sweep." That claim was true and enforced by nothing: "as of the audit sweep" is a date, not a mechanism.
     *
     * <p>This is the same asymmetry as {@link #thePublishedIndexListsExactlyThePagesInTheFolder} above, one directory
     * over. A row pointing at a deleted note fails {@link #everyRelativeLinkInTheDocsResolves}; <b>a new note nobody
     * indexed failed nothing</b>, so the index could only ever drift in the direction of being incomplete — the
     * direction a reader cannot detect, because an index gives no sign of what it omits.
     *
     * <p>Two indexes count as listing a note, because the README delegates one family to a sub-index rather than
     * duplicating it. Only bare {@code (name.md)} links are collected: a reference out of the folder carries a path
     * ({@code ../adr/…}) and is not this index's to list.
     */
    @Test void theDesignIndexListsExactlyTheNotesInTheFolder() {
        Path design = repoRoot().resolve("docs/design");
        Set<String> onDisk = new TreeSet<>();
        try (Stream<Path> files = Files.list(design)) {
            files.map(p -> p.getFileName().toString())
                    .filter(n -> n.endsWith(".md"))
                    .filter(n -> !n.equals("README.md"))  // the index does not list itself
                    .forEach(onDisk::add);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot list docs/design", e);
        }
        assertTrue(onDisk.size() >= 40, "expected the design notes, found " + onDisk.size()
                + ". If the layout changed, widen this walk — a shrinking set makes this test pass on less.");

        Set<String> listed = new TreeSet<>();
        for (String index : List.of("README.md", "vellum-rcp-index.md")) {
            Matcher m = LOCAL_NOTE.matcher(read(design.resolve(index)));
            while (m.find()) {
                listed.add(m.group(1));
            }
        }
        listed.remove("README.md");
        assertEquals(onDisk, listed,
                "docs/design/README.md (with vellum-rcp-index.md for the Workbench drill-downs) must list every note "
                        + "in the folder and no others. The README calls itself a live index and a reader trusts it "
                        + "as one, so an unlisted note is written and unreachable.");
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
        docs.add(repoRoot().resolve("README.md"));
        docs.add(repoRoot().resolve("IMPLEMENTATION.md"));
        docs.addAll(moduleReadmes());
        return docs;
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
