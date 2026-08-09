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
    }

    @Test
    void groupCommitPendingSurvivesRestartAfterFlush(@TempDir Path dir) {
        ProjectSpace original = recordedSpace(dir, ProjectSpace.DurabilityMode.GROUP_COMMIT);
        original.flush(); // the save point that fsyncs the batch

        ProjectSpace recovered = ProjectSpace.recover(dir, new InMemoryProject());
        assertEquals(original.pendingOperations(), recovered.pendingOperations());
        assertEquals(original.project(), recovered.project());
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
    }
}
