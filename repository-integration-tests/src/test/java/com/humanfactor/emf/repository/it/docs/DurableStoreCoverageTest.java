package com.humanfactor.emf.repository.it.docs;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/**
 * Every seam someone wrote an {@code InMemory} implementation of has a durable one too, or says why it does not.
 *
 * <h2>The question nobody was asking</h2>
 * Three stores have now been found holding state in a {@code ConcurrentHashMap} behind an interface whose
 * javadoc promised a durable implementation could be swapped in. The fleet lock and commit-token pair (the
 * {@code locks} and {@code commit_tokens} tables sat in the schema since V1 with nothing writing to them), the
 * tenant lifecycle's ACTIVE/SUSPENDED status (V6 — "a suspension lapsed on restart and was invisible to every
 * other node"), and tags (V8 — {@code vellum tag v1.0} bound a release label that vanished when the node that
 * served the call bounced). Each was found by accident, one at a time, years of commits apart.
 *
 * <p>None of the existing instruments could have found them. {@code SeamContractCoverageTest} asks whether a
 * seam's members are exercised and whether a multiply-implemented seam has a contract — a store with exactly one
 * implementation that happens to be a {@code HashMap} passes both. The schema guards ask that the migrator and
 * the stores describe the same tables, which says nothing about a store that has no table because nobody wrote
 * one. The falsification manifest proves the tests that exist catch what they claim, not that a claim exists.
 *
 * <h2>The derivation</h2>
 * If someone wrote an {@code InMemory<X>}, then {@code X} is state, and "does it survive a restart?" is a live
 * question about it. That is the whole rule, and it is derived from the tree rather than restated: the seam set
 * is every interface that some {@code InMemory*} class names <em>first</em> in its {@code implements} clause —
 * first, because that is the class's primary role and it keeps {@code AutoCloseable} and {@code Serializable}
 * out. A seam then needs an implementation that is not in-memory, or an {@link #EPHEMERAL} entry arguing that
 * it should not have one.
 *
 * <p>Ephemeral is a real answer, not a loophole — a best-effort event bus that says so in its own javadoc
 * genuinely must not be durable. The check is that the answer was <em>given</em>.
 */
class DurableStoreCoverageTest {

    /** A seam whose state is deliberately lost on restart, and why that is right. */
    private record Ephemeral(String seam, String why) { }

    private static final List<Ephemeral> EPHEMERAL = List.of(
            new Ephemeral("NotificationTransport",
                    "durability would contradict the seam. Its javadoc: notifications are best-effort hints, "
                            + "clients still pull via update which remains authoritative — an event is a pointer, "
                            + "so a lost one is staleness the next pull repairs rather than a wrong answer. "
                            + "InMemoryNotificationTransport bounds its queue and DISCARDS THE OLDEST on "
                            + "overflow, which is only safe because of that; persisting the queue would make a "
                            + "dropped pointer an error instead of a design decision."),
            new Ephemeral("VellumConnection",
                    "not state. It is the SWT editor's handle onto a running server — a connection, whose whole "
                            + "lifetime is one session by definition. InMemoryVellumConnection is the embedded "
                            + "variant that talks to an in-process server; what it reaches is durable, it is not."),
            new Ephemeral("VellumPresence",
                    "presence is ephemeral by specification: who is looking at what, right now. A peer who is "
                            + "gone is not present, so surviving a restart would mean showing collaborators who "
                            + "are not there. PresenceTransportContract asserts the seam makes no delivery or "
                            + "convergence guarantee at all, for the same reason."),
            new Ephemeral("MergeAuditLog",
                    "a client-side sink, not a store. The seam is one method so it can be an in-memory queryable "
                            + "store OR a lambda forwarding each event onward — into the server's append-only, "
                            + "SIEM-shipped trail, which is where durability lives. Nothing in production takes "
                            + "that forwarding path today, which is a real gap, but it is an unwired integration "
                            + "rather than a missing implementation: the durable sink already exists as "
                            + "ShippingAuditLog and wants connecting, not writing."),
            new Ephemeral("KeyUsageLog",
                    "the same shape as MergeAuditLog and the same standing: a one-method sink whose durable "
                            + "destination is the audit-shipping pipeline rather than an implementation of this "
                            + "interface. AuditingTenantKeyring writes key usage here; ShippingAuditLog is what "
                            + "carries it off the node when a deployment connects the two."));
    // EscrowVault was listed here as recorded debt, with the note that its javadoc carried the same sentence
    // tags carried. JdbcEscrowVault (schema V9) is that sentence made true, so the entry is deleted rather than
    // reworded — an excuse outliving what excused it is the failure this list is most likely to produce.

    /**
     * Directories to scan for production sources. The RCP bundles are not Maven modules and do not use
     * {@code src/main/java}, so they are named rather than discovered — and that inclusion is load-bearing:
     * {@code KeyValueStore}'s durable implementation is {@code EclipsePreferenceStore}, which lives only there.
     * Leaving the bundles out produced a confident, wrong report that the seam had no durable store, and this
     * test's own staleness guard is what caught the excuse written on the strength of it.
     */
    private static final List<String> PRODUCTION_ROOTS = List.of(
            "repository-core/src/main/java",
            "repository-client/src/main/java",
            "repository-server/src/main/java",
            "repository-clientkit/src/main/java",
            "repository-clientkit-emf/src/main/java",
            "repository-clientkit-jsonld/src/main/java",
            "repository-clientkit-testkit/src/main/java",
            "repository-transport-hessian/src/main/java",
            "vellum-sdk-emf-swt-editor/src/main/java",
            "repository-rcp");

    @Test
    void everySeamWithAnInMemoryStoreHasADurableOneOrSaysWhyNot() {
        List<String> excused = EPHEMERAL.stream().map(Ephemeral::seam).toList();
        List<String> unanswered = new ArrayList<>();
        seams().forEach((seam, implementations) -> {
            boolean durable = implementations.stream().anyMatch(c -> !c.startsWith("InMemory"));
            if (!durable && !excused.contains(seam)) {
                unanswered.add(seam + " is implemented only by " + implementations);
            }
        });
        assertTrue(unanswered.isEmpty(),
                unanswered.size() + " seam(s) hold state that no implementation makes durable. Every one found "
                        + "this way so far was a defect rather than a decision — a tag, a tenant suspension and a "
                        + "fleet lock each lived in a heap map behind a javadoc promising otherwise. Write the "
                        + "durable implementation, or record in EPHEMERAL why this state is right to lose:\n  "
                        + String.join("\n  ", unanswered));
    }

    /** An excuse decays when the seam gains a durable implementation, or stops existing. */
    @Test
    void everyEphemeralEntryStillNamesASeamThatHasNoDurableStore() {
        Map<String, TreeSet<String>> seams = seams();
        List<String> stale = new ArrayList<>();
        for (Ephemeral entry : EPHEMERAL) {
            TreeSet<String> implementations = seams.get(entry.seam());
            if (implementations == null) {
                stale.add(entry.seam() + " is excused, but no InMemory class names it any more — drop the entry");
            } else if (implementations.stream().anyMatch(c -> !c.startsWith("InMemory"))) {
                stale.add(entry.seam() + " is excused from being durable, but " + implementations
                        + " includes one that is — the excuse is now false");
            }
            assertTrue(entry.why().length() > 60,
                    entry.seam() + "'s reason is too short to be a reason. State that is thrown away on restart "
                            + "is worth one sentence saying why that is correct.");
        }
        assertTrue(stale.isEmpty(), String.join("\n  ", stale));
    }

    /**
     * The floor. A scan that stops recognising {@code implements} clauses finds no seams, and an empty map
     * satisfies the assertions above — green because it saw nothing, which is the §2.3 shape this whole family
     * of tests keeps running into.
     */
    @Test
    void theScanFindsTheInMemoryStoresAndWhatTheyImplement() {
        Map<String, TreeSet<String>> seams = seams();
        assertTrue(seams.size() >= 25,
                "only " + seams.size() + " seam(s) with an in-memory implementation found (" + seams.keySet()
                        + "); the scan has gone blind and both assertions above are now vacuous");
        assertTrue(seams.getOrDefault("TagStore", new TreeSet<>()).contains("JdbcTagStore"),
                "TagStore is the store this test was written for and it must show both implementations; found "
                        + seams.get("TagStore"));
        assertTrue(seams.getOrDefault("SessionStore", new TreeSet<>()).size() >= 2,
                "SessionStore has an in-memory and a JDBC implementation at minimum; found "
                        + seams.get("SessionStore"));
    }

    /**
     * Seams named first by some {@code InMemory*} class, mapped to every production implementation of each.
     *
     * <p>Only interfaces declared in this repository count, so a class implementing {@code Map} or
     * {@code Comparator} contributes nothing.
     */
    private static Map<String, TreeSet<String>> seams() {
        List<Path> sources = productionSources();
        TreeSet<String> declared = new TreeSet<>();
        for (Path file : sources) {
            Matcher m = Pattern.compile("(?m)^public interface (\\w+)").matcher(stripComments(read(file)));
            if (m.find()) {
                declared.add(m.group(1));
            }
        }

        TreeSet<String> inMemorySeams = new TreeSet<>();
        for (Path file : sources) {
            if (!file.getFileName().toString().startsWith("InMemory")) {
                continue;
            }
            Matcher m = Pattern.compile("class\\s+\\w+[^{]*?implements\\s+([^{]+)\\{", Pattern.DOTALL)
                    .matcher(stripComments(read(file)));
            if (m.find()) {
                String first = m.group(1).split(",")[0].trim().split("<")[0].trim();
                if (declared.contains(first)) {
                    inMemorySeams.add(first);
                }
            }
        }

        Map<String, TreeSet<String>> found = new TreeMap<>();
        for (Path file : sources) {
            String source = stripComments(read(file));
            String name = file.getFileName().toString().replace(".java", "");
            Matcher clause = Pattern.compile("implements\\s+([^{]+)\\{", Pattern.DOTALL).matcher(source);
            while (clause.find()) {
                for (String seam : inMemorySeams) {
                    if (Pattern.compile("\\b" + seam + "\\b").matcher(clause.group(1)).find()) {
                        found.computeIfAbsent(seam, k -> new TreeSet<>()).add(name);
                    }
                }
            }
        }
        return found;
    }

    private static List<Path> productionSources() {
        List<Path> files = new ArrayList<>();
        for (String root : PRODUCTION_ROOTS) {
            Path dir = repoRoot().resolve(root);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (var paths = Files.walk(dir)) {
                paths.filter(Files::isRegularFile)
                        .filter(p -> p.toString().endsWith(".java"))
                        // Relative to the scanned root, never the absolute path. Testing the absolute path for
                        // "/." was meant to skip dot-directories inside the repository and instead skipped the
                        // repository: a checkout under any dotted parent — ~/.cache/vellum-replay/tree, which is
                        // where an isolated replay runs — matched on its own location and filtered every file
                        // away. The scan then found no seams, and a check over an empty set passes. The floor
                        // below is what turned that into a verdict instead of a green.
                        .filter(p -> {
                            Path rel = dir.relativize(p);
                            return !RepoPaths.hasSegment(rel, "target")
                                    && !RepoPaths.hasSegments(rel, "src", "test")
                                    && !RepoPaths.hasHiddenSegment(rel);
                        })
                        .forEach(files::add);
            } catch (IOException e) {
                throw new UncheckedIOException("cannot walk " + dir, e);
            }
        }
        return files;
    }

    private static String stripComments(String source) {
        return source.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)//.*$", "");
    }

    private static String read(Path file) {
        try {
            return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + file, e);
        }
    }

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("repository-clientkit/pom.xml"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("cannot locate the repository root from " + Path.of("").toAbsolutePath());
        }
        return dir;
    }
}
