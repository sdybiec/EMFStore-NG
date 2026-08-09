package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SynchronizationController#previewUpdate()} (spec §7.2): the preview reports the same incoming span
 * {@code update()} applies, without mutating the workspace, and is up-to-date when head equals base.
 */
class SynchronizationControllerPreviewTest {

    private static final ModelElementId X = ModelElementId.fromString("x");

    private static ProjectSpace spaceAt(VersionId base) {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(X, "Thing"));
        return new ProjectSpace("P", project, base);
    }

    @Test
    void previewReportsIncomingSpanWithoutMutating() {
        FakeEndpoint endpoint = new FakeEndpoint();
        endpoint.head = VersionId.of("v2");
        endpoint.changes = List.of(new AttributeOperation(X, "name", null, "b"));
        ProjectSpace space = spaceAt(VersionId.of("v1"));
        SynchronizationController controller = new SynchronizationController(endpoint, space);

        UpdatePreview preview = controller.previewUpdate();

        assertEquals(VersionId.of("v1"), preview.base());
        assertEquals(VersionId.of("v2"), preview.head());
        assertFalse(preview.isUpToDate());
        assertEquals(1, preview.incoming().size());
        assertEquals(VersionId.of("v1"), space.baseVersion(), "preview must not advance the base");
    }

    @Test
    void upToDateWhenHeadEqualsBase() {
        FakeEndpoint endpoint = new FakeEndpoint();
        endpoint.head = VersionId.of("v1");
        SynchronizationController controller = new SynchronizationController(endpoint, spaceAt(VersionId.of("v1")));

        UpdatePreview preview = controller.previewUpdate();

        assertTrue(preview.isUpToDate());
        assertEquals(preview.base(), preview.head());
    }

    @Test
    void previewMatchesWhatUpdateApplies() {
        FakeEndpoint endpoint = new FakeEndpoint();
        endpoint.head = VersionId.of("v2");
        endpoint.changes = List.of(new AttributeOperation(X, "name", null, "b"));
        ProjectSpace space = spaceAt(VersionId.of("v1"));
        SynchronizationController controller = new SynchronizationController(endpoint, space);

        int previewedCount = controller.previewUpdate().incoming().size();
        UpdateResult result = controller.update();

        assertEquals(UpdateResult.Status.UPDATED, result.status());
        assertEquals(VersionId.of("v2"), space.baseVersion(), "update applied the previewed span");
        assertEquals("b", space.project().element(X).getAttribute("name"));
        assertEquals(1, previewedCount);
    }

    /** A minimal {@link RepositoryEndpoint} returning scripted head and changes. */
    private static final class FakeEndpoint implements RepositoryEndpoint {
        VersionId head;
        List<AbstractOperation> changes = List.of();

        @Override
        public Version commit(String projectId, String branch, VersionId expectedBase,
                              ChangePackage changePackage, LogMessage log, String owner) {
            throw new UnsupportedOperationException("not needed for preview");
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
            throw new UnsupportedOperationException("not needed for preview");
        }

        @Override
        public void releaseLock(String projectId, LockToken token) {
            // no-op
        }
    }
}
