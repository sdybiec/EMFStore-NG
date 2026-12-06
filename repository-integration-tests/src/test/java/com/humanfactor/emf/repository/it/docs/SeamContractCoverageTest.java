package com.humanfactor.emf.repository.it.docs;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
 * Every member a clientkit seam declares is exercised by that seam's conformance contract, or excluded with a reason
 * — and every seam with more than one implementation is on the list at all, or excused with a reason.
 *
 * <h2>Two holes, one above the other</h2>
 * The first is per-member and is what this file was written for; it is described below. The second was this file's
 * own: {@link #SEAM_LIST} is hand-written, so the three original tests could say a listed seam was fully covered and
 * could not say anything whatsoever about a seam nobody had listed. An instrument for catching uncontracted seams
 * that is itself a restated list catches only the ones already thought of. That is closed by
 * {@link #everyMultiplyImplementedSeamHasAContractOrARecordedReason}, which derives the seam set from the sources.
 *
 * <h2>The hole this closes</h2>
 * The kit's seams are verified by an abstract contract in {@code repository-clientkit-testkit}, run against the
 * in-memory fake, the production HTTP binding and (for four of them) the Hessian transport. That is a strong
 * arrangement and it had one blind spot: <b>nothing compared a contract to the interface it is the contract for</b>.
 *
 * <p>{@code RepositoryGateway} declares twelve members and its contract exercised four. The other eight are
 * {@code default} methods that throw {@code UnsupportedOperationException}, so an implementation that inherited them
 * was conformant under all three runs — and two did. The fake this kit ships could not do metamodels or history at
 * all, and the Hessian binding inherited the history pair behind a comment saying the port did not serve them, which
 * had stopped being true. Every other seam was, as it happens, at full coverage; the point is that nobody could have
 * said so.
 *
 * <p>This is the {@code testing-the-apparatus.md} §2.15 shape — a rule satisfied by the absence of the thing it is
 * about — at the level of a whole test suite rather than one assertion. The suite passed <em>because</em> the
 * members were missing from it.
 *
 * <p><b>What this deliberately does not check.</b> That a member is <em>called</em> by the contract, not that it is
 * called well. A contract naming a method once in a throwaway line satisfies this and proves little; the check is a
 * floor under the suite, not a substitute for reading it. It is the cheapest thing that would have caught the actual
 * defect, and the defect was that the members appeared nowhere at all.
 */
class SeamContractCoverageTest {

    private static final String SEAMS = "repository-clientkit/src/main/java/com/humanfactor/emf/repository/clientkit/";
    private static final String CONTRACTS =
            "repository-clientkit-testkit/src/main/java/com/humanfactor/emf/repository/clientkit/testkit/";

    /**
     * A seam interface, its contract, and the number of distinct member <em>names</em> the parse must recover.
     *
     * <p>Names, not declarations: overloads collapse, because coverage is checked by looking for {@code .name(} in
     * the contract and one such call reaches whichever overload the contract meant. {@code MetamodelBindingProvider}
     * declares four members and counts as three for that reason (its two {@code bind} overloads share a name).
     *
     * <p>The count is the floor. Both sides are read out of source by pattern, so a declaration style this parser
     * stops recognising would shrink the member set to nothing and leave every coverage assertion passing over an
     * empty list — the same trap {@code ClientRouteParityTest.theSourcesParseIntoRoutesAndCalls} guards, and the
     * one this test exists to stop being possible.
     */
    private record Seam(String label, String interfaceFile, String contractFile, int members) { }

    private static final List<Seam> SEAM_LIST = List.of(
            new Seam("RepositoryGateway", SEAMS + "repo/RepositoryGateway.java",
                    CONTRACTS + "RepositoryGatewayContract.java", 11),
            new Seam("AclGateway", SEAMS + "acl/AclGateway.java",
                    CONTRACTS + "AclGatewayContract.java", 3),
            new Seam("HistoryGateway", SEAMS + "history/HistoryGateway.java",
                    CONTRACTS + "HistoryGatewayContract.java", 7),
            new Seam("SyncGateway", SEAMS + "sync/SyncGateway.java",
                    CONTRACTS + "SyncGatewayContract.java", 12),
            new Seam("BlobTransport", SEAMS + "files/BlobTransport.java",
                    CONTRACTS + "BlobTransportContract.java", 2),
            new Seam("FileNodeStore", SEAMS + "files/FileNodeStore.java",
                    CONTRACTS + "FileNodeStoreContract.java", 5),
            new Seam("PresenceTransport", SEAMS + "realtime/PresenceTransport.java",
                    CONTRACTS + "PresenceTransportContract.java", 1),
            new Seam("SpeculationTransport", SEAMS + "realtime/SpeculationTransport.java",
                    CONTRACTS + "SpeculationTransportContract.java", 1),
            new Seam("ProjectionCache", SEAMS + "projection/ProjectionCache.java",
                    CONTRACTS + "ProjectionCacheContract.java", 4),
            new Seam("MetamodelBinding", SEAMS + "mapping/MetamodelBinding.java",
                    CONTRACTS + "MetamodelBindingContract.java", 9),
            new Seam("MetamodelBindingProvider", SEAMS + "mapping/MetamodelBindingProvider.java",
                    CONTRACTS + "MetamodelBindingContract.java", 3),
            new Seam("ModelMapper", SEAMS + "mapping/ModelMapper.java",
                    CONTRACTS + "MetamodelBindingContract.java", 4),
            new Seam("RemoteCommitNotifier", SEAMS + "realtime/RemoteCommitNotifier.java",
                    CONTRACTS + "RemoteCommitNotifierContract.java", 1),
            new Seam("ContentTypeHandler", SEAMS + "mapping/ContentTypeHandler.java",
                    CONTRACTS + "ContentTypeHandlerContract.java", 8));

    /**
     * Members a contract is right not to exercise, and why.
     *
     * <p>The sweep this test was written from found seven uncovered members, all on {@code RepositoryGateway}, and
     * every one of them was a hole rather than a decision — the list stayed empty through that whole pass. An entry
     * here means the contract <em>should not</em> reach a member; a member that simply is not reached yet belongs in
     * the contract, not on this list.
     */
    private static final Map<String, Map<String, String>> NOT_EXERCISED = Map.of(
            "ModelMapper", Map.of(
                    "toProject", "the round-trip contract is family-specific and lives with the family: a neutral "
                            + "contract cannot construct a framework model to round-trip, so EmfMappingContract in "
                            + "repository-clientkit-emf owns toProject/toModel. What belongs here is what is true of "
                            + "every mapper regardless of framework — its id and its content-type.",
                    "toModel", "see toProject: the same family-specific round trip, in the same place."));

    /**
     * A seam with more than one implementation that deliberately has no shared contract, and why.
     *
     * <p>An entry is a decision, not a to-do. A seam whose implementations simply have not been brought under a
     * contract yet belongs in {@link #SEAM_LIST}, not here.
     */
    private record Uncontracted(String seam, String why) { }

    private static final List<Uncontracted> UNCONTRACTED = List.of(
            new Uncontracted("UiExecutor",
                    "a one-method thread-affinity adapter. DirectUiExecutor runs inline, DisplayUiExecutor and "
                            + "SwtUiExecutor hand off to an SWT display; what they share is a signature, not a "
                            + "behaviour a headless contract could observe — the whole difference IS which thread, "
                            + "and a contract cannot assert that without an SWT display to assert it against."),
            new Uncontracted("KeyValueStore",
                    "the same shape: InMemoryKeyValueStore is the kit's own store and EclipsePreferenceStore is glue "
                            + "onto the platform's. VellumPreferencesRawKeyAccessTest already pins the property that "
                            + "matters across them — that callers go through the named accessors and not the raw "
                            + "keys — which is the part a shared contract would be for."),
            new Uncontracted("LocalServerLauncher",
                    "one implementation, twice. ChildProcessServerLauncher is a thin RCP adapter over "
                            + "ChildProcessLauncher (that extraction is what LocalServerChildProcessTest and "
                            + "ChildProcessLauncherTest were written for); a contract would run the same code twice "
                            + "through a different constructor."),
            new Uncontracted("ServerHandle",
                    "not two bindings of one seam but two roles: ChildProcessLauncher returns the handle it owns, "
                            + "LocalServerReaper wraps one to add shutdown-hook cleanup. The wrapper's whole point is "
                            + "that it behaves like what it wraps, which is a delegation test, not a conformance run."),
            new Uncontracted("AutoUpdateReactions",
                    "a notification sink whose two implementations differ precisely in what a user sees: "
                            + "NoUiAutoUpdateReactions is silent by design and WorkbenchAutoUpdateReactions raises "
                            + "workbench notices. There is no shared observable — a contract asserting both react "
                            + "identically would assert the opposite of the design."),
            new Uncontracted("UpdateAdmission",
                    "two admission policies that are meant to disagree: IdleOnlyGuard defers while the user types, "
                            + "DeferWhileDirtyGuard while the workspace is dirty. What is shared is not the decision "
                            + "but AutoUpdater's handling of a refusal — that a deferred update is re-offered and a "
                            + "burst collapses to one catch-up — and AutoUpdaterTest exercises that through both."),
            new Uncontracted("PresenceChannel",
                    "the handle PresenceTransport hands out, reached only through it. Both implementations are "
                            + "already run against PresenceTransportContract by way of the transport that opens "
                            + "them, so a separate channel contract would be the same run under another name."),
            new Uncontracted("SpeculationChannel",
                    "the same shape as PresenceChannel above: the handle SpeculationTransport hands out, reached "
                            + "only through it. Every case in SpeculationTransportContract drives a channel — the "
                            + "numbering, the abandon and the idempotent close are channel behaviour and are "
                            + "asserted there against both implementations, so a channel contract would be that "
                            + "run under another name."),
            new Uncontracted("OperationRenderer",
                    "presentation. BasicOperationRenderer names operations structurally and "
                            + "ElementAwareOperationRenderer resolves element names first — the difference IS the "
                            + "output, and the only law common to both (never empty, never throws on an unknown "
                            + "operation kind) is asserted in each renderer's own test."));

    /**
     * A seam with two or more implementations and no shared contract is a claim nobody checks.
     *
     * <h2>The blind spot above this one</h2>
     * {@link #SEAM_LIST} is written by hand. Its three tests check that every seam <em>on the list</em> is fully
     * covered — and cannot say a word about a seam that is not on it. So the instrument that exists to catch an
     * uncontracted seam was itself a restated list, and a new pluggable interface could arrive in the kit with two
     * bindings, no contract, and nothing to notice. That is the same shape as the {@code RepositoryGateway} hole this
     * file was written for, one level up.
     *
     * <p>The set is therefore derived, not restated: every {@code public interface} under the kit, matched against
     * every class in the tree that implements it (production sources only — a test double is not a second binding
     * unless it ships, which is why the testkit's fakes do count: they are what downstream consumers build on).
     * More than one implementation is where "they must agree" starts being a claim; one implementation is its own
     * specification and needs no contract to compare it to.
     *
     * <p>The rule is a floor, not an equality. {@code PresenceTransport} has a single implementation and a contract
     * anyway, which is fine — writing the contract first is never the error being guarded against.
     */
    @Test
    void everyMultiplyImplementedSeamHasAContractOrARecordedReason() {
        List<String> contracted = SEAM_LIST.stream().map(Seam::label).toList();
        List<String> excused = UNCONTRACTED.stream().map(Uncontracted::seam).toList();
        List<String> unaccounted = new ArrayList<>();
        multiplyImplementedSeams().forEach((seam, implementations) -> {
            if (!contracted.contains(seam) && !excused.contains(seam)) {
                unaccounted.add(seam + " is implemented by " + implementations + " and has no conformance contract");
            }
        });
        assertTrue(unaccounted.isEmpty(),
                unaccounted.size() + " kit seam(s) have more than one implementation and nothing that compares "
                        + "them. Each binding is then correct only against its own tests, and the one property a "
                        + "seam exists to assert — that a caller cannot tell which binding it got — is unstated. "
                        + "Add a contract to SEAM_LIST, or record in UNCONTRACTED why this seam does not want one:"
                        + "\n  " + String.join("\n  ", unaccounted));
    }

    /**
     * An excuse decays two ways: the seam loses its second implementation (so the exemption is answering a question
     * nobody asks any more), or it gains a contract (so the exemption now contradicts the list next to it).
     */
    @Test
    void everyRecordedReasonStillNamesASeamThatNeedsOne() {
        Map<String, TreeSet<String>> multiply = multiplyImplementedSeams();
        List<String> contracted = SEAM_LIST.stream().map(Seam::label).toList();
        List<String> stale = new ArrayList<>();
        for (Uncontracted entry : UNCONTRACTED) {
            if (!multiply.containsKey(entry.seam())) {
                stale.add(entry.seam() + " is excused from having a contract, but no longer has two implementations "
                        + "to compare — drop the entry");
            }
            if (contracted.contains(entry.seam())) {
                stale.add(entry.seam() + " is on SEAM_LIST and in UNCONTRACTED at once — it has a contract, so the "
                        + "excuse is now false");
            }
            assertTrue(entry.why().length() > 60,
                    entry.seam() + "'s reason is too short to be a reason. An exemption that does not argue for "
                            + "itself is a rubber stamp, and the next reader cannot tell whether it was ever true.");
        }
        assertTrue(stale.isEmpty(), String.join("\n  ", stale));
    }

    /**
     * The floor under the derivation, in the shape this file's own javadoc warns about: a scan that stops
     * recognising interfaces or {@code implements} clauses finds no multiply-implemented seams, and then
     * {@link #everyMultiplyImplementedSeamHasAContractOrARecordedReason} passes over an empty map — green because
     * it saw nothing, which is §2.3 exactly.
     */
    @Test
    void theScanFindsTheKitsSeamsAndTheirImplementations() {
        assertTrue(kitSeams().size() >= 30,
                "only " + kitSeams().size() + " public interface(s) found under the kit; the scan has gone blind");
        Map<String, TreeSet<String>> multiply = multiplyImplementedSeams();
        assertTrue(multiply.size() >= 15,
                "only " + multiply.size() + " multiply-implemented seam(s) found (" + multiply.keySet() + "); the "
                        + "implements-clause scan has gone blind and every coverage assertion above is now vacuous");
        assertTrue(multiply.getOrDefault("RepositoryGateway", new TreeSet<>()).size() >= 2,
                "RepositoryGateway is implemented by the HTTP binding and the testkit fake at minimum; finding "
                        + "fewer means the scan is not reading what it thinks it is");
    }

    /** Every {@code public interface} declared under the kit, by simple name. */
    private static TreeSet<String> kitSeams() {
        TreeSet<String> seams = new TreeSet<>();
        for (Path file : javaFilesUnder(repoRoot().resolve(SEAMS))) {
            Matcher m = Pattern.compile("(?m)^public interface (\\w+)").matcher(stripComments(readFile(file)));
            if (m.find()) {
                seams.add(m.group(1));
            }
        }
        return seams;
    }

    /** Kit seams with two or more production implementations, mapped to the simple names of those implementations. */
    private static Map<String, TreeSet<String>> multiplyImplementedSeams() {
        TreeSet<String> seams = kitSeams();
        Map<String, TreeSet<String>> found = new TreeMap<>();
        for (Path file : javaFilesUnder(repoRoot())) {
            String source = stripComments(readFile(file));
            String name = file.getFileName().toString().replace(".java", "");
            Matcher clause = Pattern.compile("implements\\s+([^{]+)\\{").matcher(source);
            while (clause.find()) {
                for (String seam : seams) {
                    if (Pattern.compile("\\b" + seam + "\\b").matcher(clause.group(1)).find()) {
                        found.computeIfAbsent(seam, k -> new TreeSet<>()).add(name);
                    }
                }
            }
        }
        found.values().removeIf(implementations -> implementations.size() < 2);
        return found;
    }

    /**
     * Production {@code .java} under {@code dir} — no tests, no build output, no dot-directories.
     *
     * <p>Every exclusion is matched against the path <em>relative to {@code dir}</em>, never the absolute one.
     * Testing the absolute path for {@code "/."} was meant to skip dot-directories inside the repository and
     * instead skipped the repository: a checkout under any dotted parent — {@code ~/.cache/vellum-replay/tree},
     * where an isolated replay runs — matched on its own location, filtered every file away, and left the seam
     * scan finding nothing. A coverage check over an empty set passes, so the bug read as a green.
     */
    private static List<Path> javaFilesUnder(Path dir) {
        try (var paths = Files.walk(dir)) {
            return paths.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> {
                        Path rel = dir.relativize(p);
                        return !RepoPaths.hasSegment(rel, "target")
                                && !RepoPaths.hasSegments(rel, "src", "test")
                                && !RepoPaths.hasHiddenSegment(rel);
                    })
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot walk " + dir, e);
        }
    }

    /** Lenient on encoding: one undecodable byte somewhere in the tree must not blind the whole scan. */
    private static String readFile(Path file) {
        try {
            return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + file, e);
        }
    }

    @Test
    void everySeamMemberIsExercisedByItsContract() {
        List<String> uncovered = new ArrayList<>();
        for (Seam seam : SEAM_LIST) {
            String contract = stripComments(read(seam.contractFile()));
            for (String member : membersOf(seam)) {
                if (contract.contains("." + member + "(") || excluded(seam, member)) {
                    continue;
                }
                uncovered.add(seam.label() + "." + member + " is declared by the seam and never called by "
                        + seam.contractFile().substring(seam.contractFile().lastIndexOf('/') + 1));
            }
        }
        assertTrue(uncovered.isEmpty(),
                uncovered.size() + " seam member(s) are outside their own conformance contract. Every binding is "
                        + "then conformant without implementing them — and where the seam gives the member a "
                        + "throwing default, an implementation that inherits it passes. Cover it, or record it in "
                        + "NOT_EXERCISED with a reason:\n  " + String.join("\n  ", uncovered));
    }

    @Test
    void everyExclusionNamesAMemberTheSeamStillDeclares() {
        List<String> stale = new ArrayList<>();
        for (Seam seam : SEAM_LIST) {
            for (String member : NOT_EXERCISED.getOrDefault(seam.label(), Map.of()).keySet()) {
                if (!membersOf(seam).contains(member)) {
                    stale.add(seam.label() + ": \"" + member + "\" is excluded, but the seam declares nothing by "
                            + "that name any more");
                }
            }
        }
        assertTrue(stale.isEmpty(),
                stale.size() + " exclusion(s) name a member that no longer exists. A stale exemption silently "
                        + "widens as members are renamed:\n  " + String.join("\n  ", stale));
    }

    /** The floor: each seam must parse into the number of members recorded for it. */
    @Test
    void theSeamsParseIntoTheMembersTheyDeclare() {
        for (Seam seam : SEAM_LIST) {
            assertEquals(seam.members(), membersOf(seam).size(),
                    seam.label() + " parsed into " + membersOf(seam) + ", expected " + seam.members()
                            + " member(s). Either the seam gained or lost one — update the count in the same commit "
                            + "that covers it — or the declaration style changed and this test is now checking "
                            + "almost nothing.");
        }
    }

    private static boolean excluded(Seam seam, String member) {
        return NOT_EXERCISED.getOrDefault(seam.label(), Map.of()).containsKey(member);
    }

    /**
     * Method names the interface declares, abstract and {@code default} alike.
     *
     * <p>Anchored on <b>exactly four</b> spaces followed by a character that opens a declaration, which is what a
     * member looks like here and what the body of a default method (eight spaces), a javadoc line (five, then
     * {@code *}) and a closing brace are not. Two earlier cuts were wrong in opposite directions, and both were
     * caught by {@link #theSeamsParseIntoTheMembersTheyDeclare} rather than by reading:
     *
     * <ul>
     *   <li>allowing spaces inside the return-type character class also matched {@code new …} and {@code throw new …}
     *       lines inside default bodies, so {@code UnsupportedOperationException} was reported as a member;</li>
     *   <li>forbidding them instead dropped every signature whose return type is a generic <em>with</em> a space —
     *       {@code Map<String, Role> listGrants} and {@code Map<String, VersionId> tags} — silently shrinking two
     *       seams by one member each. A scan that finds fewer members finds fewer holes and stays green.</li>
     * </ul>
     *
     * <p>So the return type is now "anything up to the first paren that is not a statement", which admits the space
     * and still cannot escape into a body.
     */
    private static TreeSet<String> membersOf(Seam seam) {
        String source = stripComments(read(seam.interfaceFile()));
        TreeSet<String> members = new TreeSet<>();
        Matcher m = Pattern.compile("(?m)^ {4}(?![ */}])(?:default |static )?[^;={}]*?(\\w+)\\(")
                .matcher(source);
        while (m.find()) {
            members.add(m.group(1));
        }
        return members;
    }

    /** Block and line comments removed, so a javadoc naming a method is never mistaken for calling it. */
    private static String stripComments(String source) {
        return source.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)//.*$", "");
    }

    private static String read(String relativePath) {
        try {
            return Files.readString(repoRoot().resolve(relativePath), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + relativePath, e);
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
