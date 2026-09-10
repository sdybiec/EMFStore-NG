package com.humanfactor.emf.repository.it.server;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.commit.JdbcCommitCoordinator;
import com.humanfactor.emf.repository.server.commit.JdbcCommitTokenStore;
import com.humanfactor.emf.repository.server.lock.JdbcLockStore;
import com.humanfactor.emf.repository.server.lock.LockManager;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A fleet node that stops mid-commit must leave the shared repository legible to the nodes that are still up.
 *
 * <h2>The fault the fleet tier did not have</h2>
 * {@code JdbcTortureRunner} spreads actors across separate {@code RepositoryService} nodes sharing one database,
 * and every fault the harness can inject lands on a <em>client</em>: an actor closes its space, or loses power
 * inside its own durable writes. The nodes were immortal. That leaves out the half of a distributed system that
 * distribution is for — a server stopping while it is halfway through writing something other servers will read.
 *
 * <h2>Why a commit is torn at all, which is not obvious from the code</h2>
 * A commit runs inside {@code JdbcCommitCoordinator.inCriticalSection}, which holds a {@code SELECT ... FOR UPDATE}
 * row lock — so it reads like a transaction and is not one. The latch row and the commit's own writes are on
 * <em>different connections</em>, and the coordinator says so: "the body's own writes autocommit". Inside,
 * {@code VersioningEngine.append} does
 *
 * <pre>
 *   provider.append(projectId, version);                    // INSERT INTO versions   — autocommitted
 *   provider.setBranchHead(projectId, branch.name(), id);   // UPDATE branches        — autocommitted
 * </pre>
 *
 * <p>so a node that stops between them leaves a version row that no branch points at. The mutex is a mutual
 * exclusion, not an atomicity: it stops two nodes interleaving, and does nothing about one node stopping.
 *
 * <h2>What this asserts, and what it deliberately does not</h2>
 * Not "no row is orphaned" — an orphan is the expected outcome and removing it would need a distributed
 * transaction across the four stores. What must hold is that an orphan is <b>inert</b>: history is read by walking
 * the branch chain from its head, so a version nothing points at is not in anyone's history, and the surviving
 * nodes must be able to read, commit, and converge exactly as if the death had not happened. The failure this
 * rules out is the one that would be permanent — a head naming a version that does not exist, a chain with a
 * missing link, a coordinator latch never released so the next commit hangs.
 */
class NodeDeathDuringCommitTest {

    private static final AtomicInteger DB = new AtomicInteger();

    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final LogMessage LOG = new LogMessage("scott", Instant.EPOCH, "msg");
    private static final String P = "fleet";

    /** The value the tortured commit sets, so a version carrying it can be counted in the chain. */
    private static final String SENTINEL = "from-the-dying-node";

    /**
     * A two-node fleet on one database: one node whose data source can be killed, one that stays up.
     *
     * <p>Everything a node touches goes through its own source — persistence, coordinator, token store, lock store
     * — so killing the source kills the node rather than one of its subsystems, which is the only failure a real
     * machine can produce.
     */
    private record Fleet(JdbcDataSource shared, DyingDataSource dying,
                         RepositoryService mortal, RepositoryService survivor) implements AutoCloseable {

        static Fleet open() {
            JdbcDataSource shared = new JdbcDataSource();
            shared.setURL("jdbc:h2:mem:node-death-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
            DyingDataSource dying = new DyingDataSource(shared);
            return new Fleet(shared, dying, node(dying), node(shared));
        }

        private static RepositoryService node(DataSource ds) {
            return new RepositoryService(new JdbcPersistenceProvider(ds))
                    .withCommitCoordinator(new JdbcCommitCoordinator(ds))
                    .withCommitTokenStore(new JdbcCommitTokenStore(ds))
                    .withLockManager(new LockManager(new JdbcLockStore(ds)));
        }

        @Override
        public void close() {
            try (Connection c = shared.getConnection(); Statement s = c.createStatement()) {
                s.execute("SHUTDOWN");
            } catch (SQLException ignored) {
                // best-effort teardown; a failed shutdown must not mask the run's outcome
            }
        }
    }

    private static InMemoryProject seedProject() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(BOOK, "Book"));
        return project;
    }

    private static ChangePackage retitle(String from, String to) {
        return new ChangePackage(List.of(new AttributeOperation(BOOK, "title", from, to)), LOG);
    }

    /**
     * At no point in a commit does a node's death leave the shared repository in a state its neighbours cannot use.
     *
     * <p>Parameterised over the death point rather than pinned to one: the commit's statement sequence is long and
     * changes whenever the coordinator, the token store or the snapshot policy changes, so a test fixed at a single
     * statement would silently stop covering the rest. It walks up until the fault stops firing, so the length is
     * discovered rather than asserted, and every reachable point is covered.
     */
    @Test
    void aNodeDyingAnywhereInACommitLeavesTheRepositoryUsableByTheSurvivor() {
        // RETRY-POLICY: not a retry loop. It walks fault-injection points, one commit per iteration against a
        // fresh fleet; the caught exception is the injected death, not a refusal, and the next iteration is a
        // different experiment rather than another attempt at this one.
        for (int dieAt = 1; dieAt <= 60; dieAt++) {
            try (Fleet fleet = Fleet.open()) {
                fleet.survivor().share(P, seedProject(), LOG);
                VersionId before = fleet.survivor().headOf(P, Branch.DEFAULT);

                fleet.dying().arm(dieAt);
                try {
                    fleet.mortal().commit(P, Branch.DEFAULT, before, retitle("Book", SENTINEL),
                            LOG, "alice");
                } catch (RuntimeException expected) {
                    // The node stopped. Whether the commit had landed first is exactly the question below.
                }
                if (!fleet.dying().died()) {
                    assertTrue(dieAt > 1, "a fleet commit must execute at least one statement");
                    break; // past the end of the sequence; every reachable death point has been covered
                }

                assertSurvivorIsUnharmed(fleet, before, dieAt);
            }
        }
    }

    /**
     * Everything the surviving node must still be able to do, stated once so the loop above reads as the fault it
     * injects rather than as a list of assertions.
     */
    private void assertSurvivorIsUnharmed(Fleet fleet, VersionId before, int dieAt) {
        String where = "the node died after statement " + dieAt + " of a fleet commit: ";

        // 1. The head names a version that exists. A head pointing at nothing is the unrecoverable failure —
        //    every checkout and every update resolves through it, so the project would be permanently unopenable.
        //    Caught and restated rather than left to propagate: the raw symptom is a resolve error deep in the
        //    engine, which says what broke and not why it is fatal.
        VersionId head = fleet.survivor().headOf(P, Branch.DEFAULT);
        try {
            assertNotNull(fleet.survivor().checkoutVersion(P, head), where + "the head resolved to nothing");
        } catch (RuntimeException unresolvable) {
            throw new AssertionError(where + "the branch head names version " + head + ", which does not exist. "
                    + "Every checkout and every update resolves through the head, so the project is now "
                    + "permanently unopenable by every node in the fleet — and no retry repairs it, because the "
                    + "client that would retry cannot read the project either.", unresolvable);
        }

        // 2. The head moved or it did not — there is no third outcome. The commit either landed before the death
        //    or it did not, and a head naming some other version would mean the death invented one.
        assertTrue(head.equals(before) || head.equals(VersionId.of("v1")),
                where + "the head is " + head + ", which is neither the version before the commit (" + before
                        + ") nor the one it would have created");

        // 3. The chain from the head is well formed. An orphan version row is expected and inert — history walks
        //    parent links from the head — so a break here would mean the orphan got into someone's history.
        List<Version> history = fleet.survivor().getHistory(P, Branch.DEFAULT);
        for (int i = 1; i < history.size(); i++) {
            assertEquals(history.get(i - 1).id(), history.get(i).previous(),
                    where + "the version chain from the head has a broken link at index " + i);
        }

        // 4. The survivor can still commit. This is the liveness half: the dying node held the coordinator's
        //    SELECT ... FOR UPDATE row lock when it stopped, and if that latch is not released the next commit on
        //    any node blocks forever — a fleet that stops accepting writes because one machine went down.
        Version next = fleet.survivor().commit(P, Branch.DEFAULT, head,
                retitle((String) fleet.survivor().checkout(P).project().element(BOOK).getAttribute("title"),
                        "from-the-survivor"),
                LOG, "bob");
        assertNotNull(next, where + "the surviving node could not commit afterwards");
        assertEquals("from-the-survivor",
                fleet.survivor().checkout(P).project().element(BOOK).getAttribute("title"),
                where + "the surviving node's commit did not land");
    }

    /**
     * Anti-vacuity: the fault must reach a commit's <em>own</em> writes, not just its preamble.
     *
     * <p>A commit reads before it writes — the token lookup, the lock check, the branch, the base version — and a
     * death among those is a commit that never began, which proves nothing about a torn one. So this pins that the
     * sequence is long enough to contain the interesting point at all, by finding a death point after which the
     * version row exists and the branch head has not moved. If no such point exists, the loop above is walking a
     * sequence with no window in it and its green means nothing.
     */
    @Test
    void someDeathPointLeavesAVersionWrittenThatTheHeadDoesNotPointAt() {
        boolean foundTornCommit = false;
        // RETRY-POLICY: not a retry loop — a search over death points for one that tears a commit. See above.
        for (int dieAt = 1; dieAt <= 60 && !foundTornCommit; dieAt++) {
            try (Fleet fleet = Fleet.open()) {
                fleet.survivor().share(P, seedProject(), LOG);
                VersionId before = fleet.survivor().headOf(P, Branch.DEFAULT);

                fleet.dying().arm(dieAt);
                try {
                    fleet.mortal().commit(P, Branch.DEFAULT, before, retitle("Book", "torn"), LOG, "alice");
                } catch (RuntimeException expected) {
                    // the point of the run
                }
                if (!fleet.dying().died()) {
                    break;
                }
                boolean headStillOld = fleet.survivor().headOf(P, Branch.DEFAULT).equals(before);
                foundTornCommit = headStillOld && rows(fleet.shared(), "versions") > countOf(fleet, before);
            }
        }
        assertTrue(foundTornCommit,
                "no death point produced a version row the branch head does not point at, so the sequence being "
                        + "walked has no torn-commit window in it and the test above is asserting over deaths that "
                        + "all happened before the commit wrote anything");
    }

    /**
     * Exactly-once survives a node dying anywhere in a commit: the retry lands the edit once, or not at all.
     *
     * <h2>Why this is the question a fleet has to answer</h2>
     * A client whose commit ends in a transport error does not know whether the server took it, so it retries with
     * the same idempotency token (spec §14.3) — and a node death is exactly the case that produces that ignorance.
     * The token is recorded <em>after</em> the branch head advances, so a death in between leaves a version in
     * history that no token matches. That ordering is the one that fails toward the recoverable side, and this
     * pins it: the retry finds its base stale, which is a rejection the sync protocol repairs, rather than finding
     * a token hit for a version nobody can see.
     *
     * <p>The reverse order is the silent one, and is what this rules out. Record the token first and a death
     * before the head moves leaves a token pointing at a version the branch does not carry: the client's retry is
     * de-duplicated, told its commit succeeded, and its work is in no history at all. <b>Visible duplication is
     * recoverable and silent loss is not</b>, which is the same trade the client's own {@code clearCommitted}
     * makes, decided here for the same reason.
     *
     * <h2>What "exactly once" is measured as</h2>
     * The number of versions in the branch chain whose change package carries the sentinel edit. Zero is
     * legitimate — the commit may have died before it wrote anything, and the client will simply commit again.
     * One is the success. Two is the failure that no later operation repairs, because both are permanent history.
     */
    @Test
    void aRetryAfterANodeDiesMidCommitLandsTheEditAtMostOnce() {
        // RETRY-POLICY: not a retry loop. The retry this names is the *client's*, made once inside each iteration
        // under one token; the loop itself walks death points, a fresh fleet per iteration.
        for (int dieAt = 1; dieAt <= 60; dieAt++) {
            try (Fleet fleet = Fleet.open()) {
                fleet.survivor().share(P, seedProject(), LOG);
                VersionId base = fleet.survivor().headOf(P, Branch.DEFAULT);
                CommitToken token = new CommitToken("retry-" + dieAt);

                fleet.dying().arm(dieAt);
                try {
                    fleet.mortal().commit(P, Branch.DEFAULT, base, retitle("Book", SENTINEL), LOG, "alice", token);
                } catch (RuntimeException expected) {
                    // The node stopped somewhere; the client cannot tell whether the commit was taken.
                }
                if (!fleet.dying().died()) {
                    break; // past the end of the sequence
                }

                // The client's retry: the same token, the same base it still believes it is on. A rejection here
                // is a correct answer (the base moved because the commit did land) and is not a failure.
                try {
                    fleet.survivor().commit(P, Branch.DEFAULT, base, retitle("Book", SENTINEL), LOG, "alice", token);
                } catch (RuntimeException rejected) {
                    // stale base — the commit landed before the death, which the next update will show the client
                }

                assertTrue(sentinelVersions(fleet) <= 1,
                        "the node died after statement " + dieAt + " of a commit and the retry landed the same "
                                + "edit a second time: the branch chain now carries " + sentinelVersions(fleet)
                                + " versions with it. Both are permanent history and no later operation removes "
                                + "either. Both guards had to miss for that: the stale-base check, which should "
                                + "have refused a retry carrying a base the first attempt already moved past, "
                                + "and the token, which should have recognised the replay behind it.");
            }
        }
    }

    /** Versions in the branch chain whose change package carries the sentinel edit — the exactly-once count. */
    private int sentinelVersions(Fleet fleet) {
        int carrying = 0;
        for (Version version : fleet.survivor().getHistory(P, Branch.DEFAULT)) {
            for (var op : version.changePackage().operations()) {
                if (op instanceof AttributeOperation attribute && SENTINEL.equals(attribute.newValue())) {
                    carrying++;
                    break;
                }
            }
        }
        return carrying;
    }

    /** How many versions the branch chain holds — the orphan-free count, to compare against the row count. */
    private int countOf(Fleet fleet, VersionId head) {
        return fleet.survivor().getHistory(P, Branch.DEFAULT).size();
    }

    private int rows(DataSource ds, String table) {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement();
             java.sql.ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            return rs.getInt(1);
        } catch (SQLException e) {
            throw new IllegalStateException("cannot count " + table, e);
        }
    }
}
