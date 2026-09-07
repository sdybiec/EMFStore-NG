package com.humanfactor.emf.repository.clientkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.FilesystemWorkspaceStore;
import com.humanfactor.emf.repository.client.workspace.WorkspaceLocator;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What survives a project space being closed and re-materialized, measured rather than assumed.
 *
 * <p>Written to decide between two candidate causes of the lost edits in the RCP's {@code OpenModelScenarioTest}:
 * that {@code ProjectSpace.record} never appends durably, or that it appends and the append is not flushed before
 * {@code close}. The measurement falsifies both — see {@link #recordedOperationsSurviveARecycle} — and finds a third
 * thing neither hypothesis predicted, pinned by {@link #aDroppedSpaceSwallowsEditsSilently}.
 */
class SpaceRecycleMeasurementTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("bk1");

    /**
     * The durable path is sound: an operation recorded into an open space is on disk before {@code close}, survives
     * it, and is replayed when the node re-materializes the space.
     */
    @Test
    void recordedOperationsSurviveARecycle(@TempDir Path root) throws IOException {
        ProjectSpaceView node = localProject(root);

        ProjectSpace opened = node.open();
        assertEquals(0, opened.pendingOperations().size(), "a fresh local project has nothing pending");
        opened.record(new AttributeOperation(BOOK, "title", null, "edited"));

        Path log = Path.of(node.handle().stateKey()).resolve("pending.log");
        long beforeClose = Files.size(log);
        assertTrue(beforeClose > 0, "record appends to the pending log as it goes, not at close");

        node.close();
        assertEquals(beforeClose, Files.size(log), "close neither truncates the log nor needs to flush it");

        ProjectSpace reopened = node.open();
        assertNotSame(opened, reopened, "close drops the space; open re-materializes a new one");
        assertEquals(1, reopened.pendingOperations().size(), "the recycled space replays what was recorded");
    }

    /**
     * CHARACTERIZATION — this pins a <b>defect</b>, not a contract. When the fix lands, this test flips.
     *
     * <p>{@code ProjectSpaceView.close()} drops the space it was handing out, but the dropped object stays alive and
     * stays writable. {@code ProjectSpace.close()} sets its pending log to null, so a {@code record} on that object
     * afterwards takes the in-memory branch only: it returns normally, the operation appears in
     * {@code pendingOperations()} of the orphan, and nothing reaches disk. Nobody resolving through the node ever
     * sees it, and no recovery replays it. An edit is accepted and lost, with no exception anywhere.
     *
     * <p>That is the mechanism behind the lost edits in {@code OpenModelScenarioTest}: whenever
     * {@code VellumLiveResource.currentSpace()} cannot resolve through the workspace — which is exactly what a
     * cleared repository session causes, hence the order dependence — it falls back to the space it captured at
     * install time, and that space is by then an orphan of this kind.
     */
    @Test
    void aDroppedSpaceSwallowsEditsSilently(@TempDir Path root) throws IOException {
        ProjectSpaceView node = localProject(root);

        ProjectSpace orphan = node.open();
        node.close();
        ProjectSpace live = node.open();
        assertNotSame(orphan, live, "the recycle forks: two live objects over one slot");

        live.record(new AttributeOperation(BOOK, "title", null, "through-the-node"));
        assertEquals(1, live.pendingOperations().size());
        assertEquals(0, orphan.pendingOperations().size(), "the two do not share in-memory state");

        Path log = Path.of(node.handle().stateKey()).resolve("pending.log");
        long durable = Files.size(log);

        // The edit that gets lost: accepted by the orphan, held in its memory, never written.
        orphan.record(new AttributeOperation(BOOK, "subtitle", null, "into-the-orphan"));
        assertEquals(1, orphan.pendingOperations().size(), "the orphan reports the edit as recorded");
        assertEquals(durable, Files.size(log), "DEFECT: and wrote nothing — its log handle was closed");

        node.close();
        assertEquals(1, node.open().pendingOperations().size(),
                "DEFECT: recovery replays only the edit that went through the node; the other is gone");
    }

    private static ProjectSpaceView localProject(Path root) {
        WorkspaceView workspace = new WorkspaceView(new WorkspaceLocator(new FilesystemWorkspaceStore(root)));
        workspace.restore();
        InMemoryProject base = new InMemoryProject();
        base.addElement(ModelElement.create(BOOK, "Book"));
        return workspace.createLocal("p1", "Drafts", base);
    }
}
