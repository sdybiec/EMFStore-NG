package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.version.VersionId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Crash-recoverable pending log (spec §14.2). */
class DurabilityTest {

    private final ModelElementId book = ModelElementId.fromString("book");

    private ProjectSpace recordedSpace(Path dir) {
        return recordedSpace(dir, ProjectSpace.DurabilityMode.SYNC_EACH);
    }

    private ProjectSpace recordedSpace(Path dir, ProjectSpace.DurabilityMode mode) {
        InMemoryProject project = new InMemoryProject();
        ProjectSpace ps = new ProjectSpace("p1", project, VersionId.of("v1"));
        ps.enableDurability(dir, mode);
        ApiChangeRecorder rec = new ApiChangeRecorder();
        rec.install(ps);
        rec.create(ModelElement.create(book, "Book"));
        rec.setAttribute(book, "title", "EMF");
        rec.setAttribute(book, "title", "EMF, 2nd ed");
        return ps;
    }

    @Test
    void pendingSurvivesRestart(@TempDir Path dir) {
        ProjectSpace original = recordedSpace(dir);

        // Simulate a crash + restart: recover from the durability dir onto the base state
        // (here the base version's snapshot is an empty project).
        ProjectSpace recovered = ProjectSpace.recover(dir, new InMemoryProject());

        assertEquals(original.pendingOperations(), recovered.pendingOperations());
        assertEquals(VersionId.of("v1"), recovered.baseVersion());
        // local state is reconstructed as base + pending
        assertEquals(original.project(), recovered.project());
        assertEquals("EMF, 2nd ed", ((InMemoryProject) recovered.project())
                .element(book).getAttribute("title"));
        recovered.close();
        original.close();
    }

    @Test
    void groupCommitPendingSurvivesRestartAfterFlush(@TempDir Path dir) {
        ProjectSpace original = recordedSpace(dir, ProjectSpace.DurabilityMode.GROUP_COMMIT);
        original.flush(); // the save point that fsyncs the batch

        ProjectSpace recovered = ProjectSpace.recover(dir, new InMemoryProject());
        assertEquals(original.pendingOperations(), recovered.pendingOperations());
        assertEquals(original.project(), recovered.project());
        recovered.close();
        original.close();
    }

    @Test
    void groupCommitRecordsSurviveAProcessRestartEvenWithoutAnExplicitFlush(@TempDir Path dir) {
        // Group-commit writes each record (no per-op fsync), so the bytes are already in the file: a
        // *process* restart still recovers them — the §14.2 "survives a restart" property. Only a power
        // loss before the next flush() could drop the un-fsync'd tail.
        ProjectSpace original = recordedSpace(dir, ProjectSpace.DurabilityMode.GROUP_COMMIT);
        // deliberately no flush()

        ProjectSpace recovered = ProjectSpace.recover(dir, new InMemoryProject());
        assertEquals(original.pendingOperations(), recovered.pendingOperations());
        recovered.close();
        original.close();
    }

    @Test
    void enableDurabilityReusesADirectoryWithAStaleLeftoverLog(@TempDir Path dir) {
        // The reported "cannot enable durability at <dir>" scenario: a prior project left a pending.log behind
        // (a best-effort delete could not remove a still-open file). Re-creating a project in the same directory
        // must succeed — truncating the stale log and rewriting the new space's pending — never throw.
        ProjectSpace stale = recordedSpace(dir);
        stale.close();                                   // release the handle (as remove()/checkpoint now do)

        ProjectSpace fresh = new ProjectSpace("p2", new InMemoryProject(), VersionId.of("v2"));
        fresh.enableDurability(dir);                     // must not throw over the leftover pending.log

        ProjectSpace recovered = ProjectSpace.recover(dir, new InMemoryProject());
        assertEquals("p2", recovered.projectId());
        assertEquals(0, recovered.pendingOperations().size(), "the stale log must be truncated on reuse");
        recovered.close();
        fresh.close();
    }

    /**
     * This asserted the opposite until the recycle was measured, and the version it asserted was the defect: an edit
     * after close updated the in-memory pending list and did not reach the log, and the test called that the
     * contract — "edits after close must not reach the durable log", which is true and was never the whole question.
     * The other half is where the edit did go, and the answer was: into an object nothing else reads. A caller that
     * makes an edit and is told it worked has no way to discover that. Refusing is the only answer that leaves the
     * two halves of the space in step. See {@code SpaceRecycleMeasurementTest} for the measurement.
     */
    @Test
    void closeIsIdempotentAndEditsAfterCloseAreRefused(@TempDir Path dir) {
        ProjectSpace ps = recordedSpace(dir);
        int durable = ps.pendingOperations().size();
        ps.close();
        ps.close(); // idempotent — a second close must not throw

        ApiChangeRecorder rec = new ApiChangeRecorder();
        rec.install(ps);
        assertThrows(IllegalStateException.class, () -> rec.setAttribute(book, "title", "post-close"),
                "an edit after close must fail rather than land only in memory");
        assertEquals(durable, ps.pendingOperations().size(), "the refused edit was not half-applied");

        ProjectSpace recovered = ProjectSpace.recover(dir, new InMemoryProject());
        assertEquals(durable, recovered.pendingOperations().size(),
                "edits after close must not reach the durable log");
        recovered.close();
    }

    @Test
    void tornTrailingRecordIsDiscarded(@TempDir Path dir) {
        ProjectSpace original = recordedSpace(dir);
        int intact = original.pendingOperations().size();

        // Append a torn record: a length prefix claiming more bytes than are present.
        Path log = dir.resolve("pending.log");
        try (FileChannel ch = FileChannel.open(log, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
            ByteBuffer torn = ByteBuffer.allocate(6);
            torn.putInt(1000);      // claims a 1000-byte body...
            torn.put((byte) 1).put((byte) 2); // ...but only 2 bytes follow
            torn.flip();
            while (torn.hasRemaining()) {
                ch.write(torn);
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        ProjectSpace recovered = ProjectSpace.recover(dir, new InMemoryProject());
        assertEquals(intact, recovered.pendingOperations().size(),
                "torn trailing record must be discarded, intact records preserved");
        recovered.close();
        original.close();
    }
}
