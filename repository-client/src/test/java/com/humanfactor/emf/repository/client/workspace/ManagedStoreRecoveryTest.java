package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.VersionId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P2 (spec §5.2, §5.3): a project space opens fully offline from state.snap + pending.log. */
class ManagedStoreRecoveryTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book-1");

    private static InMemoryProject baseWithTitle(String title) {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement book = new InMemoryModelElement(BOOK, "Book");
        book.setAttribute("title", title);
        p.addElement(book);
        return p;
    }

    private static ProjectSpaceHandle handle(Path stateDir) {
        return new ProjectSpaceHandle("proj", "mine", new ServerRef("prod"), VersionId.of("v3"), stateDir.toString());
    }

    private static String titleOf(ProjectSpace ps) {
        return (String) ps.project().element(BOOK).getAttribute("title");
    }

    @Test void opensOfflineFromSnapshotPlusPending(@TempDir Path stateDir) {
        FilesystemWorkspaceStore store = new FilesystemWorkspaceStore(stateDir);
        InMemoryProject base = baseWithTitle("A");
        store.writeSnapshot(stateDir.toString(), base);                 // snapshot the committed base (title A)

        ProjectSpace live = new ProjectSpace("proj", base, VersionId.of("v3"));
        live.enableDurability(stateDir);                     // header + empty pending.log
        AttributeOperation edit = new AttributeOperation(BOOK, "title", "A", "B");
        edit.apply(base);                                    // local edit (title -> B)
        live.record(edit);                                   // durably logged

        // crash + reopen, no server in sight. The crashed session is closed first, because a process that
        // dies releases its handles: leaving it open models a crash no real client can have, and puts a
        // second handle on the pending.log this reopen is about to read.
        live.close();
        ProjectSpace reopened = store.open(handle(stateDir));
        assertEquals("B", titleOf(reopened));                // base(A) + replayed pending(A->B)
        assertEquals(1, reopened.pendingOperations().size());
        assertEquals(VersionId.of("v3"), reopened.baseVersion());
        reopened.close();
    }

    @Test void tornTrailingRecordIsDroppedRestIntact(@TempDir Path stateDir) throws Exception {
        FilesystemWorkspaceStore store = new FilesystemWorkspaceStore(stateDir);
        InMemoryProject base = baseWithTitle("A");
        store.writeSnapshot(stateDir.toString(), base);

        ProjectSpace live = new ProjectSpace("proj", base, VersionId.of("v3"));
        live.enableDurability(stateDir);
        AttributeOperation op1 = new AttributeOperation(BOOK, "title", "A", "B");
        op1.apply(base); live.record(op1);
        AttributeOperation op2 = new AttributeOperation(BOOK, "title", "B", "C");
        op2.apply(base); live.record(op2);

        // The writing session ends before the file is tampered with and reopened — same reason as above:
        // a crash releases handles, and a live handle here would be a second one on the log under test.
        live.close();

        // simulate a torn write: lop the tail off the last record
        Path log = stateDir.resolve("pending.log");
        byte[] bytes = Files.readAllBytes(log);
        Files.write(log, Arrays.copyOf(bytes, bytes.length - 4));

        ProjectSpace reopened = store.open(handle(stateDir));
        assertEquals("B", titleOf(reopened), "op2 was torn and must be dropped; op1 survives");
        assertEquals(1, reopened.pendingOperations().size());
        reopened.close();
    }

    @Test void snapshotWriteIsAtomicAndOverwrites(@TempDir Path stateDir) {
        FilesystemWorkspaceStore store = new FilesystemWorkspaceStore(stateDir);

        store.writeSnapshot(stateDir.toString(), baseWithTitle("A"));
        assertTrue(Files.exists(stateDir.resolve("state.snap")));
        assertFalse(Files.exists(stateDir.resolve("state.snap.tmp")), "no temp file left behind");

        store.writeSnapshot(stateDir.toString(), baseWithTitle("Z"));   // overwrite
        Project reloaded = store.readSnapshot(stateDir.toString()).orElseThrow();
        assertEquals("Z", reloaded.element(BOOK).getAttribute("title"));
        assertFalse(Files.exists(stateDir.resolve("state.snap.tmp")));
    }

    @Test void openWithoutSnapshotFailsClearly(@TempDir Path stateDir) {
        FilesystemWorkspaceStore store = new FilesystemWorkspaceStore(stateDir);
        assertTrue(store.readSnapshot(stateDir.toString()).isEmpty());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> store.open(handle(stateDir)));
    }
}
