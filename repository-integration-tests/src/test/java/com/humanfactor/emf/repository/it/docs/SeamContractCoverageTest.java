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
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/**
 * Every member a clientkit seam declares is exercised by that seam's conformance contract, or excluded with a reason.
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
                    CONTRACTS + "SyncGatewayContract.java", 8),
            new Seam("BlobTransport", SEAMS + "files/BlobTransport.java",
                    CONTRACTS + "BlobTransportContract.java", 2),
            new Seam("FileNodeStore", SEAMS + "files/FileNodeStore.java",
                    CONTRACTS + "FileNodeStoreContract.java", 5),
            new Seam("PresenceTransport", SEAMS + "realtime/PresenceTransport.java",
                    CONTRACTS + "PresenceTransportContract.java", 1),
            new Seam("ProjectionCache", SEAMS + "projection/ProjectionCache.java",
                    CONTRACTS + "ProjectionCacheContract.java", 4),
            new Seam("MetamodelBinding", SEAMS + "mapping/MetamodelBinding.java",
                    CONTRACTS + "MetamodelBindingContract.java", 7),
            new Seam("MetamodelBindingProvider", SEAMS + "mapping/MetamodelBindingProvider.java",
                    CONTRACTS + "MetamodelBindingContract.java", 3),
            new Seam("ModelMapper", SEAMS + "mapping/ModelMapper.java",
                    CONTRACTS + "MetamodelBindingContract.java", 4));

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
