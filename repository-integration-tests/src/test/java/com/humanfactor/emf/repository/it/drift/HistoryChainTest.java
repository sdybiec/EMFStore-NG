package com.humanfactor.emf.repository.it.drift;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.UpdateSpan;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.drift.HistoryChain;
import com.humanfactor.emf.repository.drift.HistoryChainMismatch;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Option D</b> of {@code docs/design/detecting-model-drift.md}: a running hash over the operation history.
 *
 * <p>The note calls D "the attractive wrong answer" — attractive because it is cheap and incremental, wrong
 * because it looks like a substitute for the state digest and is not one. So this class is arranged around
 * <em>both</em> halves of that claim, and the negative is the one that keeps the rest honest:
 *
 * <ol>
 *   <li>A dropped version in transit is caught.</li>
 *   <li>A reordered pair is caught.</li>
 *   <li>An honest client agrees, so the two above are not just "this check always fires".</li>
 *   <li><b>A state divergence is NOT caught</b> — the chains stay identical while the models differ. If that
 *       test ever fails, either the fold has started depending on state, or somebody has quietly made D into
 *       something it was never claimed to be.</li>
 * </ol>
 */
class HistoryChainTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");
    private static final ModelElementId BOOK = ModelElementId.fromString("b1");

    private static Project library(String title) {
        InMemoryProject p = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("title", title);
        p.addElement(book);
        return p;
    }

    private static AbstractOperation retitle(String from, String to) {
        return new AttributeOperation(BOOK, "title", from, to);
    }

    private static RepositoryService server() {
        RepositoryService server = new RepositoryService(new InMemoryPersistenceProvider());
        server.share("P", library("Dune"), LOG);
        return server;
    }

    private static void commit(RepositoryService server, AbstractOperation op) {
        server.commit("P", Branch.DEFAULT, new ChangePackage(List.of(op), LOG), LOG);
    }

    // ---- the fold itself -------------------------------------------------------

    /**
     * The chain advances with every commit and is reproducible from the operations alone.
     *
     * <p>The second assertion is what makes the mechanism usable at all: a client that has the operations can
     * reach the server's value without asking. If folding on the client produced anything else, the chain would
     * be a number only the server could compute — which is not a checksum, it is a serial number.
     */
    @Test
    void theServerFoldsAChainAClientCanReproduce() {
        RepositoryService server = server();
        assertEquals(HistoryChain.EMPTY, server.historyChain("P", VersionId.of("v0")),
                "the root folds an empty package, so its chain must be the named empty seed — a client that "
                        + "checks out the root and folds nothing has to reach the same value");

        commit(server, retitle("Dune", "Dune Messiah"));
        VersionId head = server.headOf("P", Branch.DEFAULT);
        String serverChain = server.historyChain("P", head);

        assertNotNull(serverChain);
        assertNotEquals(HistoryChain.EMPTY, serverChain, "a commit must move the chain");
        assertEquals(HistoryChain.fold(HistoryChain.EMPTY, List.of(retitle("Dune", "Dune Messiah"))), serverChain,
                "the client's fold over the same operation does not reach the server's value, so nothing can "
                        + "verify against it");
    }

    /** Order is the whole mechanism: the same two operations the other way round must not fold alike. */
    @Test
    void reorderingTwoOperationsChangesTheChain() {
        List<AbstractOperation> forward = List.of(retitle("a", "b"), retitle("b", "c"));
        List<AbstractOperation> reversed = List.of(retitle("b", "c"), retitle("a", "b"));

        assertNotEquals(HistoryChain.fold(HistoryChain.EMPTY, forward),
                HistoryChain.fold(HistoryChain.EMPTY, reversed),
                "the fold is order-insensitive, which makes it blind to the reordering it exists to detect");
    }

    /** Dropping an operation changes the chain — the other half of "dropped or reordered". */
    @Test
    void droppingAnOperationChangesTheChain() {
        List<AbstractOperation> all = List.of(retitle("a", "b"), retitle("b", "c"), retitle("c", "d"));
        List<AbstractOperation> missingMiddle = List.of(retitle("a", "b"), retitle("c", "d"));

        assertNotEquals(HistoryChain.fold(HistoryChain.EMPTY, all),
                HistoryChain.fold(HistoryChain.EMPTY, missingMiddle),
                "a history missing a commit folds to the same value as the complete one");
    }

    // ---- end to end, through a client -----------------------------------------

    /** A client and server that saw the same operations agree — the control for the two failures below. */
    @Test
    void anHonestClientAgrees() {
        RepositoryService server = server();
        CheckoutResult checkout = server.checkout("P");
        ProjectSpace space = new ProjectSpace("P", checkout.project(), checkout.version());

        List<HistoryChainMismatch> reports = new ArrayList<>();
        SynchronizationController sync = new SynchronizationController(server, space)
                .withHistoryChainVerification(reports::add);

        commit(server, retitle("Dune", "Dune Messiah"));
        sync.update();

        assertTrue(reports.isEmpty(), "an honest client reported a history mismatch: " + reports);
        assertEquals(server.historyChain("P", server.headOf("P", Branch.DEFAULT)), space.historyChain(),
                "the client's folded chain is not the server's, so 'no report' above is about the wrong thing");
        space.close();
    }

    /**
     * <b>A dropped version in transit is caught.</b>
     *
     * <p>The endpoint is wrapped so the span it hands the client is missing one operation while the head and the
     * head chain are the server's real ones — which is exactly the shape of the failure: the server committed
     * three things, the client received two, and every other check in the system is satisfied. The state
     * validator has nothing to object to, the base version matches, and the model the client builds is a
     * perfectly well-formed model of a history that never happened.
     */
    @Test
    void aDroppedOperationInTransitIsCaught() {
        RepositoryService server = server();
        CheckoutResult checkout = server.checkout("P");
        ProjectSpace space = new ProjectSpace("P", checkout.project(), checkout.version());

        List<HistoryChainMismatch> reports = new ArrayList<>();
        SynchronizationController sync = new SynchronizationController(
                new DropsFirstOperation(server), space).withHistoryChainVerification(reports::add);

        commit(server, retitle("Dune", "Dune Messiah"));
        commit(server, retitle("Dune Messiah", "Children of Dune"));
        sync.update();

        assertFalse(reports.isEmpty(),
                "an update that delivered fewer operations than were committed reported nothing — the chain is "
                        + "not being folded, or not being compared");
        assertEquals(server.headOf("P", Branch.DEFAULT), reports.get(0).version());
        space.close();
    }

    /** <b>A reordered span in transit is caught</b>, with no operation lost — only the order changed. */
    @Test
    void aReorderedSpanInTransitIsCaught() {
        RepositoryService server = server();
        CheckoutResult checkout = server.checkout("P");
        ProjectSpace space = new ProjectSpace("P", checkout.project(), checkout.version());

        List<HistoryChainMismatch> reports = new ArrayList<>();
        SynchronizationController sync = new SynchronizationController(
                new ReversesOperations(server), space).withHistoryChainVerification(reports::add);

        commit(server, retitle("Dune", "Dune Messiah"));
        commit(server, retitle("Dune Messiah", "Children of Dune"));
        sync.update();

        assertFalse(reports.isEmpty(),
                "a span delivered in the wrong order reported nothing, which is the one failure this mechanism "
                        + "exists for and the one no other check in the system covers");
        space.close();
    }

    /**
     * <b>The negative, and the reason this class is not evidence that D replaces B and C.</b>
     *
     * <p>A replica corrupted behind the operation layer — the exact failure the state digest was built for —
     * leaves the history chains <em>identical</em>. Both sides applied the same operations in the same order;
     * one of them then had its model changed by something that was not an operation. The chain cannot see it,
     * and is not defective for not seeing it.
     *
     * <p>Asserted rather than written in a comment because the note's central claim about D rests on it:
     *
     * <blockquote>Two parties that have seen the same operations have not thereby been shown to hold the same
     * model.</blockquote>
     *
     * <p>If this test ever fails, the fold has begun depending on state and D has quietly turned into a worse,
     * slower state digest.
     */
    @Test
    void aStateDivergenceIsNotCaughtAndThatIsThePoint() {
        RepositoryService server = server();
        CheckoutResult checkout = server.checkout("P");
        ProjectSpace space = new ProjectSpace("P", checkout.project(), checkout.version());

        List<HistoryChainMismatch> reports = new ArrayList<>();
        SynchronizationController sync = new SynchronizationController(server, space)
                .withHistoryChainVerification(reports::add);

        space.project().element(BOOK).setAttribute("rogue", "corrupt"); // no operation produced this
        commit(server, retitle("Dune", "Dune Messiah"));
        sync.update();

        assertTrue(reports.isEmpty(),
                "the history chain reported a mismatch for a pure STATE divergence. Either the fold now depends "
                        + "on model state — making it an expensive state digest — or option D is being presented "
                        + "as catching something it does not: " + reports);

        // And the state check, on the same replica, does see it. Side by side so the pair is the evidence:
        // neither mechanism is a substitute for the other, and this is where that stops being an assertion.
        assertNotEquals(ProjectDigest.of(server.checkout("P").project()), ProjectDigest.of(space.project()),
                "this fixture was supposed to leave the models different; if they agree, the test above proves "
                        + "nothing because there was no divergence to miss");
        space.close();
    }

    // ---- transports that corrupt a span in flight ------------------------------

    /** Delivers the span minus its first operation, with the server's real head and head chain. */
    private record DropsFirstOperation(RepositoryService delegate)
            implements com.humanfactor.emf.repository.api.RepositoryEndpoint {

        @Override
        public UpdateSpan update(String projectId, String branch, VersionId base) {
            UpdateSpan real = delegate.update(projectId, branch, base);
            List<AbstractOperation> fewer = real.operations().isEmpty()
                    ? real.operations()
                    : real.operations().subList(1, real.operations().size());
            return new UpdateSpan(real.head(), fewer, real.headDigest(), real.headChain());
        }

        @Override
        public com.humanfactor.emf.repository.version.Version commit(
                String projectId, String branch, VersionId expectedBase, ChangePackage cp, LogMessage log,
                String owner) {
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
        public String historyChain(String projectId, VersionId version) {
            return delegate.historyChain(projectId, version);
        }

        @Override
        public com.humanfactor.emf.repository.api.LockToken acquireLock(String projectId, String owner) {
            return delegate.acquireLock(projectId, owner);
        }

        @Override
        public void releaseLock(String projectId, com.humanfactor.emf.repository.api.LockToken token) {
            delegate.releaseLock(projectId, token);
        }
    }

    /** Delivers the span's operations in reverse — nothing lost, only the order. */
    private record ReversesOperations(RepositoryService delegate)
            implements com.humanfactor.emf.repository.api.RepositoryEndpoint {

        @Override
        public UpdateSpan update(String projectId, String branch, VersionId base) {
            UpdateSpan real = delegate.update(projectId, branch, base);
            List<AbstractOperation> flipped = new ArrayList<>(real.operations());
            java.util.Collections.reverse(flipped);
            return new UpdateSpan(real.head(), flipped, real.headDigest(), real.headChain());
        }

        @Override
        public com.humanfactor.emf.repository.version.Version commit(
                String projectId, String branch, VersionId expectedBase, ChangePackage cp, LogMessage log,
                String owner) {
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
        public String historyChain(String projectId, VersionId version) {
            return delegate.historyChain(projectId, version);
        }

        @Override
        public com.humanfactor.emf.repository.api.LockToken acquireLock(String projectId, String owner) {
            return delegate.acquireLock(projectId, owner);
        }

        @Override
        public void releaseLock(String projectId, com.humanfactor.emf.repository.api.LockToken token) {
            delegate.releaseLock(projectId, token);
        }
    }
}
