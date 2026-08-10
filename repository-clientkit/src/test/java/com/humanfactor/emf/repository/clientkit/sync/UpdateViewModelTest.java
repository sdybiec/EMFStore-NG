package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.List;
import org.junit.jupiter.api.Test;

import static com.humanfactor.emf.repository.clientkit.sync.TestOps.composite;
import static com.humanfactor.emf.repository.clientkit.sync.TestOps.leaf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link UpdateViewModel} preview, counts, and conflict routing (drill-down §4, §5). */
class UpdateViewModelTest {

    @Test
    void previewReportsIncomingSpanAndCounts() {
        FakeSyncGateway gateway = new FakeSyncGateway();
        gateway.preview = new UpdatePreview(VersionId.of("v1"), VersionId.of("v4"),
                List.of(leaf("a"), composite(leaf("b"), leaf("c"))), 3);
        UpdateViewModel vm = new UpdateViewModel(gateway);

        UpdatePreview preview = vm.preview();

        assertFalse(preview.isUpToDate());
        assertEquals(3, preview.versionCount());
        assertEquals(2, preview.compositeCount());
        assertEquals(3, preview.overallCount());
    }

    @Test
    void upToDatePreviewIsEmpty() {
        FakeSyncGateway gateway = new FakeSyncGateway();
        gateway.preview = UpdatePreview.upToDate(VersionId.of("v1"));
        UpdateViewModel vm = new UpdateViewModel(gateway);
        assertTrue(vm.preview().isUpToDate());
        assertEquals(0, vm.preview().overallCount());
    }

    @Test
    void conflictResultRoutesToMerge() {
        FakeSyncGateway gateway = new FakeSyncGateway();
        gateway.updateResult = new UpdateResult(UpdateResult.Status.CONFLICT, VersionId.of("v9"));
        UpdateViewModel vm = new UpdateViewModel(gateway);

        UpdateResult result = vm.update();

        assertTrue(vm.isConflict(result), "CONFLICT hands off to the Merge Wizard");
    }

    @Test
    void updatedResultIsNotConflict() {
        FakeSyncGateway gateway = new FakeSyncGateway();
        gateway.updateResult = new UpdateResult(UpdateResult.Status.UPDATED, VersionId.of("v4"));
        UpdateViewModel vm = new UpdateViewModel(gateway);
        assertFalse(vm.isConflict(vm.update()));
    }
}
