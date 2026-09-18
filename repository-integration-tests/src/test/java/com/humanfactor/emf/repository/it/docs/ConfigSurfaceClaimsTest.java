package com.humanfactor.emf.repository.it.docs;

import com.humanfactor.emf.repository.config.ConfigKey;
import com.humanfactor.emf.repository.config.VellumConfigKeys;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Keeps what the documentation <em>says about the config surface</em> true, as distinct from what it says about
 * each key.
 *
 * <h2>Why this is a separate guard</h2>
 * {@code ConfigTest} already regenerates {@code docs/config-reference.md} from
 * {@link VellumConfigKeys#SCHEMA} and fails when the table drifts, so every row is trustworthy. What nothing
 * checked was the prose <em>about</em> that table — the design notes that say how many keys there are, how many
 * are mutable, how many carry a default. Those numbers are derived by a person reading the page, and a
 * derivation has no source to drift from.
 *
 * <p>It drifted. Four documents said the surface was 78 keys; it is 73. The extra five came from counting the
 * reference's <b>secret environment variables</b> table, whose rows look exactly like key rows and name five keys
 * already counted above them. That is the shape of miscount this file is arranged against: not a number that
 * went stale, but a number that was wrong when it was written, from a page that made the wrong count easy.
 */
@Tag("docs")
class ConfigSurfaceClaimsTest {

    private static final String REFERENCE = "docs/config-reference.md";

    private static int schemaSize() {
        return VellumConfigKeys.SCHEMA.keys().size();
    }

    /**
     * No document claims more config keys than exist.
     *
     * <h2>Why a one-sided check, and why it needs no exemptions</h2>
     * Documents legitimately state <em>partial</em> counts — 37 keys carry a default, 36 do not, 8 are booleans
     * — and a guard that demanded every "N keys" equal the total would fire on all of them and be answered with
     * an exemption list, which is how a guard becomes noise. But a partial count is <b>≤ the total by
     * construction</b>, so a number larger than the total is wrong without any judgement being required. That is
     * exactly the error that occurred (78 &gt; 73) and it is caught here by a rule rather than by a list.
     *
     * <p>It does not catch an under-count, and saying so matters more than the coverage does: the totals that
     * are actually stated are pinned individually by {@link #everyStatedTotalIsTheSchemasOwnCount}, and this
     * check is the net beneath documents nobody thought to enumerate.
     */
    @Test
    void noDocumentClaimsMoreConfigKeysThanExist() throws IOException {
        Path root = repoRoot();
        int total = schemaSize();
        Pattern counted = Pattern.compile("\\b(\\d+)\\s+(?:config\\s+|schema\\s+)?keys\\b");
        List<String> overstated = new ArrayList<>();
        for (Path doc : documents(root)) {
            List<String> lines = Files.readAllLines(doc, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                Matcher m = counted.matcher(lines.get(i));
                while (m.find()) {
                    if (Integer.parseInt(m.group(1)) > total) {
                        overstated.add(RepoPaths.slashed(root.relativize(doc)) + ":" + (i + 1)
                                + " — \"" + m.group() + "\"");
                    }
                }
            }
        }
        assertEquals(List.of(), overstated,
                "a document states more configuration keys than VellumConfigKeys.SCHEMA holds (" + total + "). "
                        + "A partial count is never larger than the whole, so this is a miscount rather than a "
                        + "stale number — check whether the secret-environment-variable table at the foot of "
                        + REFERENCE + " was counted as extra keys, which is how the last one happened: "
                        + overstated);
    }

    /**
     * The documents that state the size of the whole surface state the schema's own count.
     *
     * <p>The counterpart to the check above: that one cannot catch a number which drifts <em>downwards</em> as
     * keys are added, and these numbers are load-bearing — a note whose argument is "one boolean out of N, and
     * why it behaves unlike the other N-1" is making a claim about the whole surface, not an aside.
     *
     * <p>The list is a coverage list, not an exemption list: adding a document that states the total and
     * forgetting to add it here leaves it unguarded, which is why the check also asserts each phrase is
     * <em>present</em>. A phrase that has been reworded fails loudly rather than passing vacuously.
     */
    @Test
    void everyStatedTotalIsTheSchemasOwnCount() throws IOException {
        Path root = repoRoot();
        int total = schemaSize();
        List<String[]> claims = List.of(
                new String[] {"docs/design/the-durability-setting.md", "Vellum's config surface is " + total + " keys"},
                new String[] {"docs/design/the-durability-default.md", "The config surface is **" + total + " keys**"},
                new String[] {"docs/design/README.md", "One boolean out of " + total},
                new String[] {"docs/design/rendered/design-notes-index.html", "One boolean out of " + total},
                new String[] {"docs/design/the-config-schema-fallback.md", "of the " + total + " keys"});
        List<String> wrong = new ArrayList<>();
        for (String[] claim : claims) {
            String text = Files.readString(root.resolve(claim[0]), StandardCharsets.UTF_8);
            if (!text.contains(claim[1])) {
                wrong.add(claim[0] + " no longer says \"" + claim[1] + "\"");
            }
        }
        assertEquals(List.of(), wrong,
                "a document that states the size of the config surface does not state " + total + ", which is "
                        + "what VellumConfigKeys.SCHEMA holds. Update the document, not this test — and if the "
                        + "sentence was deliberately reworded, re-point the phrase here so it stays guarded: "
                        + wrong);
    }

    /**
     * The reference's key table is the whole surface and nothing else, and its secret table adds no keys.
     *
     * <p>This is the check aimed at the <em>mechanism</em> rather than the symptom. Counting 78 was not
     * carelessness: the page ends with a second table whose rows begin <code>| `vellum.…` |</code> exactly like
     * key rows, and the natural way to count keys — count the rows that look like keys — gives the wrong answer
     * by five. Asserting that every one of those five names a key already in the table above it makes the
     * overlap a checked fact rather than something a reader has to notice.
     */
    @Test
    void theReferencesKeyTableIsTheWholeSurfaceAndTheSecretTableAddsNothing() throws IOException {
        Path root = repoRoot();
        List<String> lines = Files.readAllLines(root.resolve(REFERENCE), StandardCharsets.UTF_8);

        Set<String> keyRows = new LinkedHashSet<>();
        Set<String> secretRows = new LinkedHashSet<>();
        Pattern row = Pattern.compile("^\\| `(vellum\\.[^`]+)` \\|");
        for (String line : lines) {
            Matcher m = row.matcher(line);
            if (!m.find()) {
                continue;
            }
            // Key rows carry the table's six columns; the secret-variable table has two.
            (line.split("\\|", -1).length >= 7 ? keyRows : secretRows).add(m.group(1));
        }

        Set<String> declared = new LinkedHashSet<>(VellumConfigKeys.SCHEMA.keys().stream().map(ConfigKey::key).toList());
        assertEquals(declared, keyRows,
                "the key table in " + REFERENCE + " is not exactly VellumConfigKeys.SCHEMA. Regenerate it from "
                        + "ConfigSchema.toMarkdown() rather than editing it");
        assertEquals(schemaSize(), keyRows.size(), "the schema holds a duplicate key name");

        List<String> strays = secretRows.stream().filter(k -> !declared.contains(k)).toList();
        assertEquals(List.of(), strays,
                "the secret-environment-variable table names something that is not a declared key, so the page "
                        + "now has rows that look like keys and are not — the exact hazard that produced a "
                        + "documented key count five too high: " + strays);
        assertTrue(!secretRows.isEmpty(), "the secret table vanished; re-point this check before trusting it");
    }

    /**
     * <b>Every boolean key's schema default is the literal its production call sites actually pass.</b>
     *
     * <h2>The gap this covers, and the larger one it does not</h2>
     * A key's default is written down twice. {@link VellumConfigKeys#SCHEMA} states one, and it is
     * <em>documentation only</em> — {@code Config.getBoolean(key, fallback)} is
     * {@code find(key).map(…).orElse(fallback)} and never consults the schema, which is read by
     * {@code validate()} for required-ness and by {@code toMarkdown()} for the reference. The value that runs is
     * the literal at each call site. Changing the schema entry alone changes the published documentation and
     * nothing else — verified by doing it: with the schema flipped to {@code "true"}, a node with no
     * configuration still came up forcing nothing.
     *
     * <p>Booleans are checked because they are tractable and because they are where a default is a policy claim
     * rather than a tuning number: every boolean call site passes a bare {@code true} or {@code false}, so the
     * comparison needs no expression evaluation. Durations and byte budgets pass constants and arithmetic
     * ({@code Duration.ofSeconds(30)}, {@code 256L * 1024 * 1024}) and are <b>not</b> covered here — the durable
     * fix for those is to let {@code Config} fall back to the schema so there is one statement instead of two,
     * which changes how every key resolves and is its own change.
     */
    @Test
    void everyBooleanKeysSchemaDefaultMatchesTheLiteralProductionPasses() throws IOException {
        Path root = repoRoot();
        List<ConfigKey> booleans = VellumConfigKeys.SCHEMA.keys().stream()
                .filter(k -> "true".equals(k.defaultValue()) || "false".equals(k.defaultValue()))
                .toList();
        assertTrue(booleans.size() >= 8,
                "only " + booleans.size() + " boolean-valued keys were found, so this check is looking at less "
                        + "of the surface than it did when written — re-point it rather than lowering the floor");

        // constant name -> schema default, so a call site can be matched by the constant it names.
        String keysSource = Files.readString(root.resolve(
                "repository-core/src/main/java/com/humanfactor/emf/repository/config/VellumConfigKeys.java"),
                StandardCharsets.UTF_8);
        List<String> mismatched = new ArrayList<>();
        List<String> unread = new ArrayList<>();
        List<Path> sources = productionSources(root);

        for (ConfigKey key : booleans) {
            Matcher declared = Pattern.compile(
                    "String\\s+([A-Z0-9_]+)\\s*=\\s*\"" + Pattern.quote(key.key()) + "\"").matcher(keysSource);
            assertTrue(declared.find(), "no VellumConfigKeys constant declares " + key.key());
            String constant = declared.group(1);
            Pattern site = Pattern.compile(
                    "getBoolean\\(\\s*(?:VellumConfigKeys\\.)?" + constant + "\\s*,\\s*(true|false)\\s*\\)");
            boolean read = false;
            for (Path src : sources) {
                Matcher m = site.matcher(Files.readString(src, StandardCharsets.UTF_8));
                while (m.find()) {
                    read = true;
                    if (!m.group(1).equals(key.defaultValue())) {
                        mismatched.add(RepoPaths.slashed(root.relativize(src)) + " passes " + m.group(1)
                                + " for " + key.key() + ", documented as " + key.defaultValue());
                    }
                }
            }
            if (!read) {
                unread.add(key.key());
            }
        }

        assertEquals(List.of(), mismatched,
                "a key's documented default is not the default that runs. The config reference states the "
                        + "schema's value and production passes its own, so an operator reading the reference "
                        + "would be told the opposite of what an unconfigured node does: " + mismatched);
        assertEquals(List.of(), unread,
                "a boolean key documents a default that no production code reads with getBoolean, so either the "
                        + "key is dead or it is read somewhere this check cannot see — and an unchecked default "
                        + "is how the two statements come apart: " + unread);
    }

    /** Markdown and rendered HTML under {@code docs/}, which is where claims about the surface are made. */
    private static List<Path> documents(Path root) throws IOException {
        try (Stream<Path> walk = Files.walk(root.resolve("docs"))) {
            return walk.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".md") || p.toString().endsWith(".html"))
                    .sorted()
                    .toList();
        }
    }

    /** Production Java sources, excluding tests — a test may pass any fallback it likes. */
    private static List<Path> productionSources(Path root) throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> RepoPaths.isMainSource(root.relativize(p)))
                    .filter(p -> !RepoPaths.isBuildOutput(root.relativize(p)))
                    .sorted()
                    .toList();
        }
    }

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve(REFERENCE))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("cannot locate the repository root from " + Path.of("").toAbsolutePath());
        }
        return dir;
    }
}
