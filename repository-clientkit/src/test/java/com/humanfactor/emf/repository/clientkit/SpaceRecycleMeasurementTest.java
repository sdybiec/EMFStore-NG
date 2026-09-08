package com.humanfactor.emf.repository.clientkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
 * thing neither hypothesis predicted, now fixed and pinned by {@link #aDroppedSpaceRefusesEdits}.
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
     * A space the node has dropped refuses edits instead of taking them nowhere.
     *
     * <p>The recycle forks: {@code ProjectSpaceView.close()} discards the space it was handing out, but the discarded
     * object is still reachable by anyone who kept a reference, and it no longer has a pending log. Every mutator on
     * {@code ProjectSpace} guards its durable half with {@code if (log != null)}, so before the guard this recorded
     * into that object's memory, fired its change listeners, returned normally, and wrote nothing — an edit accepted
     * and lost, with no exception anywhere. Measured: the pending log did not grow by a byte, and re-opening replayed
     * only the edit that had gone through the node.
     *
     * <p>Now it throws, which is what makes holding a space across a close findable rather than merely expensive.
     */
    @Test
    void aDroppedSpaceRefusesEdits(@TempDir Path root) throws IOException {
        ProjectSpaceView node = localProject(root);

        ProjectSpace dropped = node.open();
        node.close();
        ProjectSpace live = node.open();
        assertNotSame(dropped, live, "the recycle forks: two objects over one slot");

        live.record(new AttributeOperation(BOOK, "title", null, "through-the-node"));
        assertEquals(1, live.pendingOperations().size());
        assertEquals(0, dropped.pendingOperations().size(), "the two do not share in-memory state");

        Path log = Path.of(node.handle().stateKey()).resolve("pending.log");
        long durable = Files.size(log);

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> dropped.record(new AttributeOperation(BOOK, "subtitle", null, "into-the-dropped-one")),
                "recording into a dropped space must fail rather than write to nowhere");
        assertTrue(refused.getMessage().contains("closed project space"), refused.getMessage());

        assertEquals(0, dropped.pendingOperations().size(), "the refused edit was not half-applied");
        assertEquals(durable, Files.size(log), "and nothing was written");

        // Reading a dropped space is still fine — teardown paths ask it questions.
        assertEquals(0, dropped.pendingOperations().size());

        node.close();
        assertEquals(1, node.open().pendingOperations().size(), "the edit that went through the node survives");
    }

    /**
     * A node the workspace discards is closed on its way out, so it cannot become a second open space over one slot.
     *
     * <p>{@code restore()} rebuilds the node list from the registry and used to simply clear it. Clearing a node's
     * reference does not clear its space: an opened node holds a materialized space with the {@code pending.log}
     * handle open, so the discarded one kept the file locked and — once the replacement node materialized its own —
     * both appended to the same log while each saw only its own pending list. An editor holding one then disagreed
     * with the one Commit reads, with neither obviously wrong. This is the harder half of the same defect as
     * {@link #aDroppedSpaceRefusesEdits}: there, the stale space was closed and silent; here it was open.
     */
    @Test
    void restoreClosesTheNodesItDiscards(@TempDir Path root) {
        WorkspaceView workspace = new WorkspaceView(new WorkspaceLocator(new FilesystemWorkspaceStore(root)));
        workspace.restore();
        InMemoryProject base = new InMemoryProject();
        base.addElement(ModelElement.create(BOOK, "Book"));
        ProjectSpaceView node = workspace.createLocal("p1", "Drafts", base);
        ProjectSpace held = node.open();

        workspace.restore(); // rebuilds the nodes; the one above is discarded

        assertNotSame(node, workspace.project("Drafts").orElseThrow(), "restore replaced the node");
        assertThrows(IllegalStateException.class,
                () -> held.record(new AttributeOperation(BOOK, "title", null, "into-the-discarded-node")),
                "the discarded node's space must be closed, not left open over the same log");
    }

    private static ProjectSpaceView localProject(Path root) {
        WorkspaceView workspace = new WorkspaceView(new WorkspaceLocator(new FilesystemWorkspaceStore(root)));
        workspace.restore();
        InMemoryProject base = new InMemoryProject();
        base.addElement(ModelElement.create(BOOK, "Book"));
        return workspace.createLocal("p1", "Drafts", base);
    }
}
