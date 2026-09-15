package com.humanfactor.emf.repository.clientkit.sync;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The kit's route to the containment invariants: {@code ControllerSyncGateway.withContainment} installs them on the
 * gateway's own {@link com.humanfactor.emf.repository.client.workspace.ConflictSurface}, so {@link SyncGateway#conflicts()}
 * reports them.
 *
 * <h2>Why the gateway needs a method at all</h2>
 * The gateway builds its conflict surface internally and never exposed it, so a consumer holding a
 * {@link SyncGateway} could not reach {@code ConflictSurface.withContainment} — the seam would have had both ends
 * and no middle, which is word for word why {@code withPreCommitValidator} exists beside it. Both take the thing a
 * metamodel contributes: that one a {@code ModelValidator}, this one a {@link ContainmentPolicy}.
 *
 * <h2>The shape under test</h2>
 * Move-vs-move. Two actors reparent one child into two different parents; the adds land on <em>different</em> owner
 * elements, so the pairwise detector never pairs them and the merge grades zero decisions. The inbox has no hard
 * Decision to show and the merged state has a child with two containers — which is the case for putting these on the
 * soft path rather than the blocking one.
 */
class ControllerSyncGatewayContainmentTest {

    private static final ModelElementId PARENT_A = ModelElementId.fromString("a");
    private static final ModelElementId PARENT_B = ModelElementId.fromString("b");
    private static final ModelElementId CHILD = ModelElementId.fromString("child");
    private static final ContainmentPolicy OWNS = ContainmentPolicy.of(Set.of("owns"));

    private static AbstractOperation owns(ModelElementId parent) {
        return new MultiReferenceOperation(parent, "owns", true, 0, List.of(CHILD));
    }

    /** A space at v1 already holding the local reparent, against an endpoint whose head carries the other one. */
    private static ControllerSyncGateway gatewayWithBothReparents() {
        InMemoryProject project = new InMemoryProject();
        for (ModelElementId id : List.of(PARENT_A, PARENT_B, CHILD)) {
            project.addElement(ModelElement.create(id, "Node"));
        }
        ProjectSpace space = new ProjectSpace("P", project, VersionId.of("v1"));
        space.record(owns(PARENT_A)); // the local side, applied and pending

        FakeEndpoint endpoint = new FakeEndpoint();
        endpoint.head = VersionId.of("v2");
        endpoint.changes = List.of(owns(PARENT_B)); // the incoming side
        return new ControllerSyncGateway(endpoint, space, (projectId, branch) -> List.of());
    }

    @Test
    void withContainmentMakesTheGatewayReportADoubleContainer() {
        ConflictInbox box = gatewayWithBothReparents().withContainment(OWNS).conflicts();

        assertTrue(box.decisions().isEmpty(), "move-vs-move is ungraded — that is the premise");
        assertTrue(box.softWarnings().stream().anyMatch(w -> w.contains("is contained 2 times")),
                "the merged state has one child in two containers: " + box.softWarnings());
    }

    @Test
    void theGatewayDoesNotCheckContainmentByDefault() {
        ConflictInbox box = gatewayWithBothReparents().conflicts();

        assertFalse(box.softWarnings().stream().anyMatch(w -> w.contains("is contained 2 times")),
                "without a policy nothing knows `owns` is containment: " + box.softWarnings());
    }

    /** Passing {@code null} turns them back off, as {@code withPreCommitValidator(null)} ungates commits. */
    @Test
    void passingNullTurnsThemOffAgain() {
        ConflictInbox box = gatewayWithBothReparents().withContainment(OWNS).withContainment(null).conflicts();

        assertFalse(box.softWarnings().stream().anyMatch(w -> w.contains("is contained 2 times")),
                box.softWarnings().toString());
    }

    private static final class FakeEndpoint implements RepositoryEndpoint {
        VersionId head;
        List<AbstractOperation> changes = List.of();

        @Override
        public Version commit(String projectId, String branch, VersionId expectedBase,
                              ChangePackage changePackage, LogMessage log, String owner) {
            throw new UnsupportedOperationException("the inbox never commits");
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
            throw new UnsupportedOperationException("the inbox never locks");
        }

        @Override
        public void releaseLock(String projectId, LockToken token) {
            // no-op
        }
    }
}
