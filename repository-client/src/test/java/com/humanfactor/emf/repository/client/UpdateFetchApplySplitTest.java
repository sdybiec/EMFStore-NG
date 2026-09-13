package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.progress.ProgressSink;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Splitting {@code update()} into a fetch and an apply.
 *
 * <h2>What the split is for, and it is two things</h2>
 * A host that wants the round trip off its writer loop cannot have it from one call that fetches and then rewrites
 * the model: the rewrite has to be serialized with editing, and in a GUI that means the loop. Split, the wait goes
 * to a worker and only the rewrite hops back.
 *
 * <p>And an update cannot report a denominator without it. The number of incoming operations is not knowable until
 * the span arrives, so a single call can offer a bar over a total it does not have, or no bar at all. Split, the
 * total is real before the first operation is applied.
 */
class UpdateFetchApplySplitTest {

    private static final ModelElementId X = ModelElementId.fromString("x");

    private static ProjectSpace spaceAt(VersionId base) {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(X, "Thing"));
        return new ProjectSpace("P", project, base);
    }

    /** Records the reported task, so the denominator is asserted rather than assumed. */
    private static final class Recording implements ProgressSink {
        private final List<String> calls = new ArrayList<>();

        @Override public void begin(String task, int total) {
            calls.add("begin:" + total);
        }

        @Override public void worked(int units) {
            calls.add("worked:" + units);
        }

        @Override public void done() {
            calls.add("done");
        }
    }

    private static FakeEndpoint serverAt(VersionId head, AbstractOperation... incoming) {
        FakeEndpoint endpoint = new FakeEndpoint();
        endpoint.head = head;
        endpoint.changes = List.of(incoming);
        return endpoint;
    }

    @Test
    void theSplitLandsWhatTheSingleCallLands() {
        ProgressSink ignored = ProgressSink.NONE;
        ProjectSpace whole = spaceAt(VersionId.of("v1"));
        ProjectSpace split = spaceAt(VersionId.of("v1"));
        AttributeOperation incoming = new AttributeOperation(X, "name", null, "b");

        UpdateResult inOneCall =
                new SynchronizationController(serverAt(VersionId.of("v2"), incoming), whole).update();

        SynchronizationController controller =
                new SynchronizationController(serverAt(VersionId.of("v2"), incoming), split);
        UpdateResult inTwo = controller.applyUpdate(controller.fetchUpdate(), ignored);

        assertEquals(inOneCall.status(), inTwo.status());
        assertEquals(whole.baseVersion(), split.baseVersion(), "both advanced the base to head");
        assertEquals(((InMemoryProject) whole.project()).element(X).getAttribute("name"),
                ((InMemoryProject) split.project()).element(X).getAttribute("name"),
                "and both applied the same incoming change");
    }

    @Test
    void theApplyReportsARealTotalAndReachesIt() {
        ProjectSpace space = spaceAt(VersionId.of("v1"));
        SynchronizationController controller = new SynchronizationController(
                serverAt(VersionId.of("v2"),
                        new AttributeOperation(X, "a", null, "1"),
                        new AttributeOperation(X, "b", null, "2"),
                        new AttributeOperation(X, "c", null, "3")),
                space);
        Recording progress = new Recording();

        controller.applyUpdate(controller.fetchUpdate(), progress);

        assertEquals(List.of("begin:3", "worked:1", "worked:1", "worked:1", "done"), progress.calls,
                "a total of three, reached one operation at a time — the denominator a single update() could not have");
    }

    /** The fetch mutates nothing, which is the property that lets it run off a writer loop. */
    @Test
    void fetchingAloneChangesNothing() {
        ProjectSpace space = spaceAt(VersionId.of("v1"));
        SynchronizationController controller = new SynchronizationController(
                serverAt(VersionId.of("v2"), new AttributeOperation(X, "name", null, "b")), space);

        controller.fetchUpdate();

        assertEquals(VersionId.of("v1"), space.baseVersion(), "the fetch did not advance the base");
        assertEquals(null, ((InMemoryProject) space.project()).element(X).getAttribute("name"),
                "the fetch did not touch the model");
    }

    /**
     * A span applied to a workspace that has moved is refused.
     *
     * <p>The hazard the split creates and a single call could not have: between the fetch and the apply the
     * workspace can advance, and those operations were diffed against the base at fetch time. Applied onto a
     * different state they land on something nothing compared them to — silently, leaving a replica holding a
     * state no server ever produced. The base travels with the span so this costs one comparison to detect.
     */
    @Test
    void aSpanIsRefusedIfTheWorkspaceMovedSinceItWasFetched() {
        ProjectSpace space = spaceAt(VersionId.of("v1"));
        SynchronizationController controller = new SynchronizationController(
                serverAt(VersionId.of("v2"), new AttributeOperation(X, "name", null, "b")), space);

        PendingUpdate stale = controller.fetchUpdate();
        controller.update(); // somebody else advanced this workspace in the meantime

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> controller.applyUpdate(stale, ProgressSink.NONE));
        assertTrue(refused.getMessage().contains("moved from v1 to v2"), refused.getMessage());
        assertTrue(refused.getMessage().contains("fetch again"), refused.getMessage());
    }

    /** An up-to-date fetch applies cleanly and says nothing, because there is nothing to count. */
    @Test
    void anUpToDateSpanOpensNoTask() {
        ProjectSpace space = spaceAt(VersionId.of("v1"));
        SynchronizationController controller =
                new SynchronizationController(serverAt(VersionId.of("v1")), space);
        Recording progress = new Recording();

        UpdateResult result = controller.applyUpdate(controller.fetchUpdate(), progress);

        assertEquals(UpdateResult.Status.UP_TO_DATE, result.status());
        assertTrue(progress.calls.isEmpty(), "no task for no work: " + progress.calls);
    }

    private static final class FakeEndpoint implements RepositoryEndpoint {
        VersionId head;
        List<AbstractOperation> changes = List.of();

        @Override
        public Version commit(String projectId, String branch, VersionId expectedBase,
                              ChangePackage changePackage, LogMessage log, String owner) {
            throw new UnsupportedOperationException("not needed for the split");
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
            throw new UnsupportedOperationException("not needed for the split");
        }

        @Override
        public void releaseLock(String projectId, LockToken token) {
            // no-op
        }
    }
}
