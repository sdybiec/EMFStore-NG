package com.humanfactor.emf.repository.clientkit.testkit;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>A new remote seam must arrive with a contract.</b> The conformance TCK is only as complete as the set of seams
 * someone remembered to write a contract for, and that set is invisible — a gateway added without one looks exactly
 * like a gateway that has one, from every angle except this test.
 *
 * <p>{@code SyncGateway} is the reason it exists. It was the largest seam in the kit, it carried the whole sync
 * protocol, three private stub fakes stood in for it, and it went without a contract for as long as the TCK has
 * existed — because nothing enumerated what was missing.
 *
 * <p>The rule is the naming convention the kit already follows: a remote seam is an interface whose name ends in
 * {@code Gateway} or {@code Transport}, and each must have a {@code <Name>Contract} in this package.
 */
class EverySeamHasAContractTest {

    /**
     * Seams knowingly without a contract, each with the reason. This list is the weak point of any such check, so
     * it is small, it is named in the failure message, and every entry says what would close it — an exemption
     * whose justification is invisible is indistinguishable from an oversight.
     */
    private static final Map<String, String> EXEMPT = new TreeMap<>();
    // Empty, and worth keeping empty. PresenceTransport sat here with a reasoned exemption — ephemeral,
    // best-effort, "no durable state to conform over" — which was wrong: the seam's lifecycle and its
    // announce-idempotence rules are exactly conformable, and PresenceTransportContract now pins them against
    // both the in-memory hub and the real WebSocket. An exemption is a hypothesis about a seam, not a fact.

    @Test
    void everyRemoteSeamInTheKitHasAConformanceContract() throws IOException {
        Set<String> seams = remoteSeams();
        Set<String> contracts = contractNames();

        /*
         * Anti-vacuity floor. Every assertion below is of the form "nothing is missing", which an EMPTY scan
         * satisfies trivially: no seams found, nothing missing, green. Proven, not theorised — narrowing the
         * discovery suffix to one that matches no file left this class passing 3/3.
         *
         * The floors are the counts that existed when this was written. A seam or a contract being ADDED never
         * trips them; the scan silently finding nothing does.
         */
        assertTrue(seams.size() >= 6,
                "only " + seams.size() + " remote seams discovered (expected at least 6) — the scan has stopped "
                        + "finding them, and 'every seam has a contract' is vacuously true over an empty set");
        assertTrue(contracts.size() >= 9,
                "only " + contracts.size() + " contracts discovered (expected at least 9) — the contract scan is "
                        + "broken, which would make every seam look uncovered rather than covered");

        Set<String> missing = new TreeSet<>(seams);
        missing.removeIf(seam -> contracts.contains(seam + "Contract") || EXEMPT.containsKey(seam));

        assertTrue(missing.isEmpty(), () -> "these remote seams have no conformance contract: " + missing
                + "\nAdd <Name>Contract in " + EverySeamHasAContractTest.class.getPackageName()
                + " and bind it to both the fake and the production implementation, or add the seam to EXEMPT with"
                + " the reason it cannot have one. Currently exempt: " + EXEMPT);
    }

    @Test
    void everyExemptionNamesASeamThatStillExists() throws IOException {
        // An exemption for a seam that has been renamed or deleted is a hole nobody can see: it silently excuses
        // whatever takes that name next.
        Set<String> seams = remoteSeams();
        assertEquals(Set.of(), new TreeSet<>(EXEMPT.keySet()).stream()
                        .filter(name -> !seams.contains(name)).collect(java.util.stream.Collectors.toSet()),
                "an exemption names a seam that no longer exists: " + EXEMPT.keySet() + " vs " + seams);
    }

    @Test
    void noExemptionSurvivesTheContractItSaidWasImpossible() throws IOException {
        // Borrowed from ClientRouteParityTest, which fails when a recorded gap has been closed: a debt list that
        // lists paid debts stops being read. An exemption is an argument that a seam cannot be conformed over, so
        // the moment its contract exists the argument is refuted and the entry must go — otherwise it sits there
        // excusing a seam that is already covered, and the next reader trusts it.
        Set<String> contracts = contractNames();
        Set<String> refuted = new TreeSet<>(EXEMPT.keySet());
        refuted.removeIf(seam -> !contracts.contains(seam + "Contract"));

        assertEquals(Set.of(), refuted,
                "these seams are exempt but now have a contract — delete the exemption: " + refuted);
    }

    /** Interfaces in repository-clientkit whose name marks them a remote seam. */
    private static Set<String> remoteSeams() throws IOException {
        Set<String> seams = new TreeSet<>();
        Path root = moduleSources("repository-clientkit");
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String type = file.getFileName().toString().replace(".java", "");
                if (!type.endsWith("Gateway") && !type.endsWith("Transport")) {
                    continue;
                }
                if (Files.readString(file).contains("public interface " + type)) {
                    seams.add(type);
                }
            }
        }
        return seams;
    }

    /** The {@code *Contract} types this package ships. */
    private static Set<String> contractNames() throws IOException {
        Set<String> contracts = new TreeSet<>();
        Path dir = moduleSources("repository-clientkit-testkit")
                .resolve("com/humanfactor/emf/repository/clientkit/testkit");
        try (Stream<Path> files = Files.list(dir)) {
            files.map(f -> f.getFileName().toString())
                    .filter(name -> name.endsWith("Contract.java"))
                    .forEach(name -> contracts.add(name.replace(".java", "")));
        }
        return contracts;
    }

    /** {@code <module>/src/main/java}, found by walking up to the directory that holds the reactor's modules. */
    private static Path moduleSources(String module) {
        for (Path p = Path.of(System.getProperty("user.dir")).toAbsolutePath(); p != null; p = p.getParent()) {
            Path candidate = p.resolve(module).resolve("src/main/java");
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("could not locate " + module + " from " + System.getProperty("user.dir"));
    }
}
