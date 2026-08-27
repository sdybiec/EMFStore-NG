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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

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
 */
class DocLinksTest {

    /** Link targets that are deliberately not files in this repo. */
    private static final Pattern EXTERNAL = Pattern.compile("^(https?:|mailto:|#).*");

    private static final Pattern MD_LINK = Pattern.compile("\\]\\(([^)\\s]+)\\)");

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

    /** The documentation set: everything under docs/, plus the two documents a reader sees first. */
    private static List<Path> documents() {
        List<Path> docs = new ArrayList<>();
        try (Stream<Path> tree = Files.walk(repoRoot().resolve("docs"))) {
            tree.filter(p -> p.getFileName().toString().endsWith(".md")).sorted().forEach(docs::add);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot walk docs/", e);
        }
        docs.add(repoRoot().resolve("README.md"));
        docs.add(repoRoot().resolve("IMPLEMENTATION.md"));
        return docs;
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
