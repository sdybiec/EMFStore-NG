package com.humanfactor.emf.repository.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.version.VersionId;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The desktop log's base-version stamp is checksummed, and a <b>live</b> stamp that cannot be read stops recovery.
 *
 * <h2>Why refuse rather than fall back</h2>
 * A stamp is live only between a rebase's rename and its sidecar write, when the sidecar still names the base from
 * before the merge. Falling back to the sidecar — what a torn stamp did until 2026-12-08 — pairs the rebased batch with
 * that base, and the next sync merges the same incoming span twice: finding&nbsp;#5. So a damaged live stamp throws
 * {@link UnreadablePendingLogStampException}, and the batch stays on disk.
 *
 * <p>The window is built directly, as {@code PowerLossBetweenRenameAndSidecarTest} builds it: rebase, then put the
 * old sidecar back. Then the stamp is damaged the way a disk damages one.
 */
class ADamagedStampRefusesRecoveryTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    /** Where a checksummed stamp's body starts: marker, length, checksum. */
    private static final int STAMP_BODY = 3 * Integer.BYTES;

    private static List<AbstractOperation> batch(String... titles) {
        return Arrays.stream(titles).<AbstractOperation>map(t -> new AttributeOperation(BOOK, "title", null, t)).toList();
    }

    /** A workspace caught between a rebase's rename and its sidecar write: the new batch, the old sidecar. */
    private static Path inTheRebaseWindow(Path dir) throws IOException {
        FilePendingLog log = new FilePendingLog(dir, true);
        try {
            log.writeHeader("p", VersionId.of("v1"), null);
            byte[] oldSidecar = Files.readAllBytes(dir.resolve("header"));
            log.rebase(batch("a", "b"), "p", VersionId.of("v2"), null);
            RebaseWindow.cutAfterTheRename(dir, oldSidecar); // the cut: neither the sidecar write nor the retire
        } finally {
            log.close();
        }
        return dir.resolve("pending.log");
    }

    private static PendingLogHeader headerOf(Path dir) {
        FilePendingLog reader = new FilePendingLog(dir, true);
        try {
            return reader.readHeader();
        } finally {
            reader.close();
        }
    }

    private static List<AbstractOperation> recordsOf(Path dir) {
        FilePendingLog reader = new FilePendingLog(dir, true);
        try {
            return reader.readAll();
        } finally {
            reader.close();
        }
    }

    private static void damage(Path file, java.util.function.Consumer<byte[]> how) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        how.accept(bytes);
        Files.write(file, bytes);
    }

    @Test
    void anIntactLiveStampNamesTheRebasedBase(@TempDir Path dir) throws IOException {
        inTheRebaseWindow(dir);
        assertEquals(VersionId.of("v2"), headerOf(dir).baseVersion(), "the stamp outranks the stale sidecar");
    }

    @Test
    void aStampWhoseBodyCameBackAsZerosRefusesRecovery(@TempDir Path dir) throws IOException {
        Path file = inTheRebaseWindow(dir);
        damage(file, bytes -> Arrays.fill(bytes, STAMP_BODY, STAMP_BODY + 2, (byte) 0));

        UnreadablePendingLogStampException refused = assertThrows(UnreadablePendingLogStampException.class,
                () -> headerOf(dir));
        assertTrue(refused.getMessage().contains("checksum"), refused.getMessage());
        assertEquals(batch("a", "b"), recordsOf(dir), "the batch is untouched, and still readable past the stamp");
    }

    @Test
    void aStampWithOneFlippedBitRefusesRecovery(@TempDir Path dir) throws IOException {
        Path file = inTheRebaseWindow(dir);
        damage(file, bytes -> bytes[STAMP_BODY + 1] ^= 0x01); // "v2" becomes "v3": a well-formed, wrong base

        assertThrows(UnreadablePendingLogStampException.class, () -> headerOf(dir));
    }

    @Test
    void aTornStampRefusesRecoveryRatherThanFallingBackToTheStaleSidecar(@TempDir Path dir) throws IOException {
        Path file = inTheRebaseWindow(dir);
        byte[] bytes = Files.readAllBytes(file);
        Files.write(file, Arrays.copyOf(bytes, STAMP_BODY + 1)); // the stamp's head, and one byte of its body

        // Until 2026-12-08 this read the sidecar and answered v1 — the pre-merge base, for a rebased batch.
        assertThrows(UnreadablePendingLogStampException.class, () -> headerOf(dir));
    }

    @Test
    void aDamagedRetiredStampIsNotRefused(@TempDir Path dir) throws IOException {
        inTheRebaseWindow(dir);
        FilePendingLog log = new FilePendingLog(dir, true);
        try {
            log.writeHeader("p", VersionId.of("v2"), null); // retires the stamp: the sidecar is current again
        } finally {
            log.close();
        }
        damage(dir.resolve("pending.log"), bytes -> bytes[STAMP_BODY] ^= 0x01);

        assertEquals(VersionId.of("v2"), headerOf(dir).baseVersion(), "a retired stamp is never read for its contents");
        assertEquals(batch("a", "b"), recordsOf(dir));
    }

    @Test
    void aStampWrittenBeforeChecksumsIsStillRead(@TempDir Path dir) throws IOException {
        inTheRebaseWindow(dir);
        byte[] body = "v2\n".getBytes(StandardCharsets.UTF_8);
        ByteBuffer legacy = ByteBuffer.allocate(1024).putInt(-1).putInt(body.length).put(body); // [-1][len][body]
        for (AbstractOperation op : batch("a", "b")) {
            byte[] bytes = WireCodec.encodeOpBinary(op);
            legacy.putInt(bytes.length).put(bytes);
        }
        Files.write(dir.resolve("pending.log"), Arrays.copyOf(legacy.array(), legacy.position()));

        assertEquals(VersionId.of("v2"), headerOf(dir).baseVersion());
        assertNull(headerOf(dir).commitToken());
        assertEquals(batch("a", "b"), recordsOf(dir));
    }
}
