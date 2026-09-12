package com.humanfactor.emf.repository.it.health;

import com.humanfactor.emf.repository.client.health.ClientMetricsSnapshot;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>A counter nothing compares is decoration</b> — {@code docs/design/client-diagnostics-and-metrics.md} §3's rule,
 * enforced rather than quoted.
 *
 * <p>Every field of {@link ClientMetricsSnapshot} must be written by production code <b>outside</b> the
 * {@code client.health} package. That exclusion is the whole test: {@code ClientHealth} calls every
 * {@code ClientMetrics} method by construction, so a scan that counted those would pass for a counter no client
 * path ever touches — the guard would be satisfied by the thing it is supposed to be checking.
 *
 * <p>It is a source scan rather than a runtime assertion because the alternative is worse. Driving all nineteen
 * counters end-to-end needs a shed 503, a dropped WebSocket, an expired session and a lost lease; a test that
 * reached seventeen of them would leave two unguarded and look complete. A scan reaches all of them and claims
 * less: it proves a <em>writer exists</em>, not that the writer is correct — which is what the behavioural tests
 * beside it are for.
 *
 * <h2>The three exclusions, each forced by a false pass elsewhere in this tree</h2>
 * A comment is not a call, an import is not a call, and a string literal that happens to contain a method name is
 * not a call. {@code ProductionControlReachabilityTest} learned all three the same way, and a scan that skips them
 * reports coverage from its own documentation.
 */
class EveryClientCounterHasAProductionWriterTest {

    /**
     * Which {@link com.humanfactor.emf.repository.client.health.ClientHealth} method writes each counter.
     *
     * <p>Written out rather than derived from the field name. A naming rule ({@code commitsLanded} →
     * {@code commitLanded}) would work for most and quietly mis-derive the rest — {@code operationsReceived} is
     * written by {@code updateApplied}, {@code reauthentications} by {@code reauthenticating} — and a guard whose
     * mapping is a guess fails in whichever direction the guess is wrong. The map is the claim;
     * {@link #theMapCoversEveryCounter()} is what keeps it honest when a counter is added.
     */
    private static final Map<String, String> WRITERS = new LinkedHashMap<>();

    static {
        WRITERS.put("commitsAttempted", "commitAttempted");
        WRITERS.put("commitsLanded", "commitLanded");
        WRITERS.put("commitsRejectedStaleBase", "commitRejectedStaleBase");
        WRITERS.put("commitsRefusedLocked", "commitRefusedLocked");
        WRITERS.put("updatesApplied", "updateApplied");
        WRITERS.put("updatesUpToDate", "updateUpToDate");
        WRITERS.put("operationsReceived", "updateApplied");   // the same event carries both
        WRITERS.put("retriesExhausted", "retriesExhausted");
        WRITERS.put("exchangesSucceeded", "exchangeSucceeded");
        WRITERS.put("exchangesShed", "exchangeShed");
        WRITERS.put("exchangesRefusedDraining", "exchangeRefusedDraining");
        WRITERS.put("exchangesFailed", "exchangeFailed");
        WRITERS.put("reauthentications", "reauthenticating");
        WRITERS.put("streamDisconnects", "streamDisconnected");
        WRITERS.put("streamReconnects", "streamReconnected");
        WRITERS.put("driftChecksAgreed", "driftAgreed");
        WRITERS.put("driftChecksDrifted", "driftDetected");
        WRITERS.put("driftChecksUnverified", "driftUnverified");
        WRITERS.put("historyMismatches", "historyMismatch");
    }

    /**
     * Adding a counter without naming its writer fails here.
     *
     * <p>This is the half that makes the map above a guard instead of a list that rots. Without it, a nineteenth
     * counter could be added, go unwritten, and this class would still report every counter it knew about as
     * covered.
     */
    @Test
    void theMapCoversEveryCounter() {
        List<String> counters = new ArrayList<>();
        for (RecordComponent component : ClientMetricsSnapshot.class.getRecordComponents()) {
            counters.add(component.getName());
        }
        assertTrue(counters.size() >= 19,
                "only " + counters.size() + " counters found on the snapshot — reflection is not reading the "
                        + "record, so every assertion below is about nothing");
        assertEquals(new TreeSet<>(counters), new TreeSet<>(WRITERS.keySet()),
                "the writer map and the snapshot's fields have diverged. A counter with no named writer is the "
                        + "decoration this test exists to refuse; a mapping for a counter that no longer exists is "
                        + "a guard pointing at nothing.");
    }

    @Test
    void everyCounterIsWrittenBySomethingOutsideTheHealthPackage() {
        Map<String, String> sources = productionSources();
        assertTrue(sources.size() >= 40,
                "the scan read only " + sources.size() + " production sources, which is too few to be the client "
                        + "modules — it is looking in the wrong place and a clean result would mean nothing");

        List<String> unwritten = new ArrayList<>();
        for (Map.Entry<String, String> counter : WRITERS.entrySet()) {
            String method = counter.getValue();
            boolean written = sources.entrySet().stream().anyMatch(e -> calls(e.getValue(), method));
            if (!written) {
                unwritten.add(counter.getKey() + " (expects a call to " + method + ")");
            }
        }
        assertEquals(List.of(), unwritten,
                "counter(s) with no production writer outside client.health. Either wire the event where it "
                        + "happens, or delete the counter: a counter nothing writes reports zero forever, and a "
                        + "dashboard cannot tell that from a client where nothing went wrong. " + unwritten);
    }

    /** Whether {@code source} calls {@code method}, as a call or a method reference, in code rather than prose. */
    private static boolean calls(String source, String method) {
        String code = stripCommentsAndStrings(source);
        return Pattern.compile("(?:\\.|::)\\s*" + Pattern.quote(method) + "\\s*(?:\\(|[,)\\s])")
                .matcher(code).find();
    }

    /**
     * Removes block comments, line comments and string literals — in that order, and in one pass over the text.
     *
     * <p>Order matters: stripping line comments first would cut a {@code //} inside a string literal and unbalance
     * everything after it. Character literals are left alone; a method name cannot fit in one.
     */
    private static String stripCommentsAndStrings(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int i = 0;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '*') {
                int end = source.indexOf("*/", i + 2);
                i = end < 0 ? source.length() : end + 2;
            } else if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '/') {
                int end = source.indexOf('\n', i);
                i = end < 0 ? source.length() : end;
            } else if (c == '"') {
                int j = i + 1;
                while (j < source.length() && source.charAt(j) != '"') {
                    j += source.charAt(j) == '\\' ? 2 : 1;
                }
                i = j + 1;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    /**
     * Production Java under the client modules, excluding the {@code client.health} package itself.
     *
     * <p>Also excluding imports, which are stripped per-line rather than by parsing: an
     * {@code import ...ClientHealth;} is not a use of it, and {@code ProductionControlReachabilityTest} was
     * fooled by exactly that.
     */
    private static Map<String, String> productionSources() {
        Map<String, String> sources = new LinkedHashMap<>();
        for (String module : List.of("repository-client", "repository-clientkit", "repository-clientkit-emf")) {
            Path main = repoRoot().resolve(module).resolve("src/main/java");
            if (!Files.isDirectory(main)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(main)) {
                walk.filter(p -> p.getFileName().toString().endsWith(".java"))
                        .filter(p -> !p.getParent().getFileName().toString().equals("health"))
                        .forEach(p -> sources.put(p.toString(), readWithoutImports(p)));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return sources;
    }

    private static String readWithoutImports(Path file) {
        try {
            StringBuilder kept = new StringBuilder();
            for (String line : Files.readAllLines(file)) {
                if (!line.stripLeading().startsWith("import ")) {
                    kept.append(line).append('\n');
                }
            }
            return kept.toString();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path repoRoot() {
        Path here = Paths.get("").toAbsolutePath();
        for (Path candidate = here; candidate != null; candidate = candidate.getParent()) {
            if (Files.isRegularFile(candidate.resolve("pom.xml"))
                    && Files.isDirectory(candidate.resolve("repository-client"))) {
                return candidate;
            }
        }
        throw new IllegalStateException("repository root not found from " + here);
    }
}
