package com.humanfactor.emf.repository.clientkit;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Coverage for the SWT-free {@link WorkspaceStorageFormat} — the shared wording the RCP "manage local data" view renders
 * from a {@link WorkspaceStorageReport}, kept testable without a display (ADR 0016).
 */
class WorkspaceStorageFormatTest {

    private static WorkspaceUsage usage(String name, boolean open, int pending) {
        return new WorkspaceUsage(name, "id-" + name, ProjectState.CHECKED_OUT, open, pending);
    }

    @Test
    void humanBytesScalesOnABinaryLadder() {
        assertEquals("0 B", WorkspaceStorageFormat.humanBytes(0));
        assertEquals("512 B", WorkspaceStorageFormat.humanBytes(512));
        assertEquals("2.0 KB", WorkspaceStorageFormat.humanBytes(2048));
        assertEquals("5.0 MB", WorkspaceStorageFormat.humanBytes(5 * 1024 * 1024));
        assertEquals("12 MB", WorkspaceStorageFormat.humanBytes(12L * 1024 * 1024));
        assertEquals("3.0 GB", WorkspaceStorageFormat.humanBytes(3L * 1024 * 1024 * 1024));
    }

    @Test
    void humanBytesClampsNegativesToZero() {
        assertEquals("0 B", WorkspaceStorageFormat.humanBytes(-42));
    }

    @Test
    void pendingLabelDistinguishesClosedCleanAndDirty() {
        assertEquals("—", WorkspaceStorageFormat.pendingLabel(usage("Closed", false, 0)));
        assertEquals("clean", WorkspaceStorageFormat.pendingLabel(usage("Clean", true, 0)));
        assertEquals("1 pending edit", WorkspaceStorageFormat.pendingLabel(usage("One", true, 1)));
        assertEquals("3 pending edits", WorkspaceStorageFormat.pendingLabel(usage("Many", true, 3)));
    }

    @Test
    void summaryPluralizesAndFoldsInTheCacheFootprint() {
        WorkspaceStorageReport empty = new WorkspaceStorageReport(List.of(), 0L);
        assertEquals("0 projects · 0 pending edits · 0 B cached", WorkspaceStorageFormat.summary(empty, 0L));

        WorkspaceStorageReport one = new WorkspaceStorageReport(List.of(usage("Drafts", true, 1)), 0L);
        assertEquals("1 project · 1 pending edit · 1.5 MB cached",
                WorkspaceStorageFormat.summary(one, 3L * 512 * 1024)); // 1.5 MiB
    }
}
