package com.humanfactor.emf.repository.it.drift;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.api.UpdateSpan;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.drift.HistoryChainMismatch;
import com.humanfactor.emf.repository.drift.HistoryDivergence;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Narrowing a history divergence</b> — turning "a bit is wrong" into "it entered during this update".
 *
 * <p>A chain mismatch at head says only that <em>something before it</em> differed. Because the endpoint takes an
 * arbitrary version, a client can binary-search its own record of folded values to find where agreement stopped.
 *
 * <p>Two things about that search are worth testing directly rather than trusting, and both are stated as claims
 * in the code they test:
 *
 * <ul>
 *   <li><b>It costs O(log n) round trips</b>, not n. The count is carried on the result precisely so this is
 *       observable rather than asserted in a comment.</li>
 *   <li><b>It localises to a span, never to a commit.</b> That is a property of the wire format — a span arrives
 *       as a flat operation list — and a test that only checked "it found something" would let the stronger
 *       claim creep into the documentation unchallenged.</li>
 * </ul>
 */
class HistoryBisectionTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");
    private static final ModelElementId BOOK = ModelElementId.fromString("b1");

    private static Project library() {
        InMemoryProject p = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("title", "t0");
        p.addElement(book);
        return p;
    }

    private static AbstractOperation retitle(int n) {
        return new AttributeOperation(BOOK, "title", "t" + (n - 1), "t" + n);
    }

    /** A server with a root plus {@code commits} single-operation commits. */
    private static RepositoryService serverWith(int commits) {
        RepositoryService server = new RepositoryService(new InMemoryPersistenceProvider());
        server.share("P", library(), LOG);
        for (int i = 1; i <= commits; i++) {
            server.commit("P", Branch.DEFAULT, new ChangePackage(List.of(retitle(i)), LOG), LOG);
        }
        return server;
    }

    /**
     * A client that updates after every commit, so it lands on — and records — every version.
     *
     * <p>{@code corruptFrom} is the 1-based commit number from which the transport starts dropping an operation;
     * 0 leaves the transport honest.
     */
    private record Fixture(RepositoryService server, ProjectSpace space, SynchronizationController sync,
                           List<HistoryChainMismatch> mismatches, Counting transport) { }

    private static Fixture clientSteppingThrough(int commits, int corruptFrom) {
        RepositoryService server = new RepositoryService(new InMemoryPersistenceProvider());
        server.share("P", library(), LOG);
        CheckoutResult checkout = server.checkout("P");
        ProjectSpace space = new ProjectSpace("P", checkout.project(), checkout.version());

        Counting transport = new Counting(server);
        List<HistoryChainMismatch> mismatches = new ArrayList<>();
        SynchronizationController sync = new SynchronizationController(transport, space)
                .withHistoryChainVerification(mismatches::add);

        // RETRY-POLICY: none needed — this is not a commit-with-rebase loop. It is a sequential driver that
        // commits on the SERVER side and then updates the single client, with one thread and no contending
        // writer, so there is no rejected commit to retry and nothing to race against. The shape the guard
        // exists to catch is a client retrying its own rejected commit a fixed number of times; each iteration
        // here advances the history by construction and cannot fail for contention.
        for (int i = 1; i <= commits; i++) {
            server.commit("P", Branch.DEFAULT, new ChangePackage(List.of(retitle(i)), LOG), LOG);
            transport.dropOne = corruptFrom > 0 && i >= corruptFrom;
            sync.update();
        }
        transport.dropOne = false;
        transport.calls = 0; // the search's own round trips are what the count below is about
        return new Fixture(server, space, sync, mismatches, transport);
    }

    // ---- the record ------------------------------------------------------------

    /** A client that steps through every version records every version, seed included. */
    @Test
    void theRecordCoversEveryVersionTheClientLandedOn() {
        Fixture f = clientSteppingThrough(6, 0);

        List<VersionId> recorded = f.space().recordedChainVersions();
        assertEquals(7, recorded.size(),
                "expected the checked-out root plus six updates; the seed is recorded too, or a divergence "
                        + "present at checkout would look like one predating the window: " + recorded);
        assertEquals(VersionId.of("v0"), recorded.get(0), "the record must start at the version seeded from");
        assertEquals(f.server().headOf("P", Branch.DEFAULT), recorded.get(recorded.size() - 1));
        assertNotNull(f.space().chainAt(VersionId.of("v3")));
    }

    /** The record is bounded, and the bound is the search's reach — so it is asserted rather than assumed. */
    @Test
    void theRecordIsBounded() {
        ProjectSpace space = new ProjectSpace("P", library(), VersionId.of("v0"));
        for (int i = 0; i < ProjectSpace.CHAIN_RECORD_LIMIT + 40; i++) {
            space.recordHistoryChain(VersionId.of("v" + i), "chain1:" + i);
        }

        assertEquals(ProjectSpace.CHAIN_RECORD_LIMIT, space.recordedChainVersions().size());
        assertNull(space.chainAt(VersionId.of("v0")), "the oldest entries must be evicted, not retained");
        assertNotNull(space.chainAt(VersionId.of("v" + (ProjectSpace.CHAIN_RECORD_LIMIT + 39))));
        assertEquals(VersionId.of("v40"), space.recordedChainVersions().get(0),
                "eviction must take the oldest, so the surviving window is the newest run of versions");
        space.close();
    }

    // ---- the search ------------------------------------------------------------

    /** An honest client has nothing to narrow, and the search says so rather than inventing a span. */
    @Test
    void anHonestClientYieldsNoDivergence() {
        Fixture f = clientSteppingThrough(6, 0);
        assertTrue(f.mismatches().isEmpty(), "the fixture was supposed to be honest: " + f.mismatches());
        assertNull(f.sync().bisectHistory(), "a client that agrees everywhere must not be handed a span");
    }

    /**
     * The search finds the first version that disagrees, and bounds it from below.
     *
     * <p>The transport starts dropping operations at commit 4, so the client's fold matches through v3 and
     * diverges from v4 onwards. The answer is the pair (v3, v4) — the update that carried it.
     */
    @Test
    void theSearchNarrowsToTheUpdateThatIntroducedIt() {
        Fixture f = clientSteppingThrough(8, 4);
        assertFalse(f.mismatches().isEmpty(), "the corrupt transport reported nothing, so there is no divergence "
                + "to narrow and this test would pass for the wrong reason");

        HistoryDivergence found = f.sync().bisectHistory();
        assertNotNull(found, "a client with a reported mismatch must be able to narrow it");
        assertTrue(found.isBounded(), "the record contains agreeing versions, so the span must be bounded below");
        assertEquals(VersionId.of("v3"), found.lastAgreed(), "v1–v3 were delivered intact");
        assertEquals(VersionId.of("v4"), found.firstDisagreed(), "the drop began at the fourth commit");
        assertNotEquals(found.serverChain(), found.clientChain());
    }

    /**
     * <b>The cost claim, checked.</b> Nine recorded versions searched in at most four calls, not nine.
     *
     * <p>Asserted because the result carries a round-trip count for exactly this purpose, and a count nothing
     * reads is a comment. A linear scan would pass every other test in this class.
     */
    @Test
    void theSearchIsLogarithmicNotLinear() {
        Fixture f = clientSteppingThrough(8, 4);
        HistoryDivergence found = f.sync().bisectHistory();

        int recorded = f.space().recordedChainVersions().size();
        assertEquals(9, recorded, "nine recorded versions is what makes the bound below meaningful");
        assertTrue(found.roundTrips() <= 4,
                "the search took " + found.roundTrips() + " round trips over " + recorded + " versions, which is "
                        + "a linear scan wearing a binary search's name");
        assertEquals(found.roundTrips(), f.transport().calls,
                "the reported count does not match the calls actually made, so the number is decoration");
    }

    /**
     * <b>It narrows to a span, not a commit — and that limit is the test.</b>
     *
     * <p>Here the client updates once across three commits, so it lands only on the root and the head. The
     * divergence is genuinely inside that span, and the honest answer is the span: v0 → v3. A future change that
     * claimed per-commit precision would have to break this.
     */
    @Test
    void aMultiCommitSpanNarrowsToTheSpanAndNoFurther() {
        RepositoryService server = new RepositoryService(new InMemoryPersistenceProvider());
        server.share("P", library(), LOG);
        CheckoutResult checkout = server.checkout("P");
        ProjectSpace space = new ProjectSpace("P", checkout.project(), checkout.version());

        Counting transport = new Counting(server);
        List<HistoryChainMismatch> mismatches = new ArrayList<>();
        SynchronizationController sync = new SynchronizationController(transport, space)
                .withHistoryChainVerification(mismatches::add);

        for (int i = 1; i <= 3; i++) { // three commits, then ONE update across all of them
            server.commit("P", Branch.DEFAULT, new ChangePackage(List.of(retitle(i)), LOG), LOG);
        }
        transport.dropOne = true;
        sync.update();
        transport.dropOne = false;

        assertFalse(mismatches.isEmpty(), "the corrupt span was not reported, so there is nothing to narrow");
        assertEquals(List.of(VersionId.of("v0"), VersionId.of("v3")), space.recordedChainVersions(),
                "a client that updated once across three commits can only have landed on v0 and v3 — a span "
                        + "arrives as a flat operation list, so there is no v1 or v2 value to record");

        HistoryDivergence found = sync.bisectHistory();
        assertNotNull(found);
        assertEquals(VersionId.of("v0"), found.lastAgreed());
        assertEquals(VersionId.of("v3"), found.firstDisagreed(),
                "the narrowest honest answer is the whole span the client applied in one update; reporting a "
                        + "single commit here would be precision the client cannot have");
        space.close();
    }

    /**
     * When the record has no agreeing version, the answer says <em>predates the window</em> rather than naming
     * its oldest entry as the cause.
     *
     * <p><b>Reaching this state took a correction.</b> The first version of this test corrupted the transport
     * from the very first update and expected an unbounded answer. It got a bounded one, correctly: the seed is
     * fetched from the server, so v0 agrees by construction and bounds the span from below. Which is a property
     * worth stating rather than patching around — <b>a seeded client always has a lower bound</b>, and the only
     * way to lose it is for the bounded window to roll past the agreeing prefix.
     *
     * <p>So that is what this builds: a record whose oldest retained entry already disagrees, which is what a
     * long-running client looks like after {@link ProjectSpace#CHAIN_RECORD_LIMIT} versions have gone by. The
     * record is populated directly, because reaching it through updates would mean driving hundreds of commits
     * to test one branch.
     */
    @Test
    void aDivergenceOlderThanTheRecordIsReportedAsUnbounded() {
        RepositoryService server = serverWith(5);
        ProjectSpace space = new ProjectSpace("P", library(), VersionId.of("v5"));

        // Every retained entry disagrees: the agreeing prefix, seed included, has been evicted.
        for (int i = 1; i <= 5; i++) {
            space.recordHistoryChain(VersionId.of("v" + i), "chain1:not-what-the-server-folded-" + i);
        }
        SynchronizationController sync = new SynchronizationController(server, space)
                .withHistoryChainVerification(m -> { });

        HistoryDivergence found = sync.bisectHistory();
        assertNotNull(found, "every recorded version disagrees, so there is certainly a divergence to report");
        assertFalse(found.isBounded(),
                "no recorded version agrees, so the span has no lower bound and the report must say so rather "
                        + "than naming the oldest recorded version as the cause");
        assertEquals(VersionId.of("v1"), found.firstDisagreed(), "the oldest retained entry is where it surfaces");
        assertTrue(found.detail().contains("predates the window"), found.detail());
        space.close();
    }

    private static void assertNotEquals(String a, String b) {
        org.junit.jupiter.api.Assertions.assertNotEquals(a, b);
    }

    /** A transport that counts calls and can drop one operation from a span. */
    private static final class Counting implements RepositoryEndpoint {
        private final RepositoryService delegate;
        private boolean dropOne;
        private int calls;

        Counting(RepositoryService delegate) {
            this.delegate = delegate;
        }

        @Override
        public UpdateSpan update(String projectId, String branch, VersionId base) {
            UpdateSpan real = delegate.update(projectId, branch, base);
            List<AbstractOperation> ops = real.operations();
            if (dropOne && !ops.isEmpty()) {
                ops = ops.subList(1, ops.size());
            }
            return new UpdateSpan(real.head(), ops, real.headDigest(), real.headChain());
        }

        @Override
        public String historyChain(String projectId, VersionId version) {
            calls++;
            return delegate.historyChain(projectId, version);
        }

        @Override
        public Version commit(String projectId, String branch, VersionId expectedBase, ChangePackage cp,
                              LogMessage log, String owner) {
            return delegate.commit(projectId, branch, expectedBase, cp, log, owner);
        }

        @Override
        public VersionId headOf(String projectId, String branch) {
            return delegate.headOf(projectId, branch);
        }

        @Override
        public List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
            return delegate.getChanges(projectId, from, to);
        }

        @Override
        public LockToken acquireLock(String projectId, String owner) {
            return delegate.acquireLock(projectId, owner);
        }

        @Override
        public void releaseLock(String projectId, LockToken token) {
            delegate.releaseLock(projectId, token);
        }
    }
}
