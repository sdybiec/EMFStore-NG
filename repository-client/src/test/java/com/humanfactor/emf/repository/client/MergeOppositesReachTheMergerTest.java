package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.conflict.ConflictDetector;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.merge.MergeChoice;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code withMergeOpposites} puts the bidirectional opposite-endpoint overlay on the <b>merger</b>, and the
 * merge then grades a contradiction that neither operation names.
 *
 * <h2>Observed through the merge, not through the seam</h2>
 * The interesting claim is not "the setter set something" — it is that a real
 * {@link SynchronizationController#resolve} run reaches the overlay. So the policy here counts the decisions it
 * is asked about: with the overlay it is consulted, without it the same two operations merge silently and
 * whichever side the rebase keeps is the one that wins.
 *
 * <h2>Why the merger may carry a detector the gate does not</h2>
 * Normally it may not — this class's unified-wiring constructor exists precisely so a gate and a merger cannot
 * grade by different strategies. The exception is structural: the default gate,
 * {@code AlwaysConflictDetection}, blocks on <em>any</em> incoming change against <em>any</em> local pending
 * change, which is a strict superset of anything a strategy can grade, so it can never wave through what the
 * merger would stop. {@link #theSeamRefusesAGateThatIsNotMaximallyCoarse()} is the assertion that keeps that
 * precondition a guard rather than a comment.
 */
class MergeOppositesReachTheMergerTest {

    private static final ModelElementId GRIMM = ModelElementId.fromString("grimm");
    private static final ModelElementId ANDERSEN = ModelElementId.fromString("andersen");
    private static final ModelElementId TALE = ModelElementId.fromString("tale");

    /** ExtLibrary's own shape: {@code Book.author} is the single-valued end of {@code Writer.books}. */
    private static final Set<String> AUTHOR = Set.of("author");

    /** {@code writer.books += tale}, carrying the opposite the metamodel declares. */
    private static AbstractOperation claims(ModelElementId writer) {
        return new MultiReferenceOperation(writer, "books", true, "author", true, 0, List.of(TALE));
    }

    private static ProjectSpace libraryAtV1() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(new InMemoryModelElement(GRIMM, "Writer"));
        p.addElement(new InMemoryModelElement(ANDERSEN, "Writer"));
        p.addElement(new InMemoryModelElement(TALE, "Book"));
        return new ProjectSpace("P", p, VersionId.of("v1"));
    }

    /** Local pending: grimm claims the book. Incoming: andersen claims the same book. */
    private static SynchronizationController contested(FakeEndpoint server, ProjectSpace space) {
        AbstractOperation local = claims(GRIMM);
        local.apply(space.project());
        space.record(local);
        server.head = VersionId.of("v2");
        server.changes = List.of(claims(ANDERSEN));
        return new SynchronizationController(server, space);
    }

    /** Counts what the merge asked about, and keeps local so the run completes either way. */
    private static final class CountingPolicy implements HeadlessMergePolicy {
        final List<Decision> asked = new ArrayList<>();

        @Override
        public MergeChoice decide(Decision decision) {
            asked.add(decision);
            return MergeChoice.ACCEPT_LOCAL;
        }
    }

    @Test
    void withoutTheOverlayTheMergeIsNeverAskedAboutTheContestedEndpoint() {
        FakeEndpoint server = new FakeEndpoint();
        SynchronizationController controller = contested(server, libraryAtV1());

        CountingPolicy policy = new CountingPolicy();
        controller.resolve(policy);

        assertTrue(policy.asked.isEmpty(),
                "the two adds are on different owners, so nothing pairs them: " + policy.asked);
    }

    @Test
    void withTheOverlayTheMergeGradesIt() {
        FakeEndpoint server = new FakeEndpoint();
        SynchronizationController controller = contested(server, libraryAtV1()).withMergeOpposites(AUTHOR);

        CountingPolicy policy = new CountingPolicy();
        controller.resolve(policy);

        assertFalse(policy.asked.isEmpty(),
                "tale.author is forced to two owners and the merge must put that to the policy");
    }

    /** An empty set leaves the merger exactly as it was, so the seam cannot install an inert overlay. */
    @Test
    void anEmptySetIsANoOp() {
        FakeEndpoint server = new FakeEndpoint();
        SynchronizationController controller = contested(server, libraryAtV1());
        assertSame(controller, controller.withMergeOpposites(Set.of()));
        assertSame(controller, controller.withMergeOpposites(null));

        CountingPolicy policy = new CountingPolicy();
        controller.resolve(policy);
        assertTrue(policy.asked.isEmpty(), "an empty overlay grades nothing: " + policy.asked);
    }

    /**
     * The precondition, enforced. Against a fine-grained gate the merger and the gate must share one detector, so
     * installing an overlay on one of them is refused here rather than discovered later as a disagreement.
     */
    @Test
    void theSeamRefusesAGateThatIsNotMaximallyCoarse() {
        SynchronizationController fineGrained = new SynchronizationController(
                new FakeEndpoint(), libraryAtV1(), "default",
                ConflictDetector.reservationBacked(FeatureConflictPolicy.defaults()), "c1");

        IllegalStateException refused =
                assertThrows(IllegalStateException.class, () -> fineGrained.withMergeOpposites(AUTHOR));

        assertTrue(refused.getMessage().contains("share one detector"), refused.getMessage());
        assertTrue(refused.getMessage().contains("FineGrainedConflictDetection"),
                "the message must name the gate it found: " + refused.getMessage());
    }

    private static final class FakeEndpoint implements RepositoryEndpoint {
        VersionId head = VersionId.of("v1");
        List<AbstractOperation> changes = List.of();

        @Override
        public Version commit(String projectId, String branch, VersionId expectedBase,
                              ChangePackage changePackage, LogMessage log, String owner) {
            throw new UnsupportedOperationException("not needed: resolve() merges without committing");
        }

        @Override
        public VersionId headOf(String projectId, String branch) {
            return head;
        }

        @Override
        public List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
            return changes;
        }

        @Override
        public LockToken acquireLock(String projectId, String owner) {
            throw new UnsupportedOperationException("not needed");
        }

        @Override
        public void releaseLock(String projectId, LockToken token) {
            // no-op
        }
    }

    /** Guards the fixture itself: the two operations really are on different owners, which is the premise. */
    @Test
    void theTwoOperationsWriteToDifferentOwners() {
        assertEquals(GRIMM, claims(GRIMM).modelElementId());
        assertEquals(ANDERSEN, claims(ANDERSEN).modelElementId());
    }
}
