package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A power loss <b>between the rename and the sidecar</b> must not leave a token that belongs to a batch which is
 * no longer there.
 *
 * <h2>The window, and why no armed test can reach it</h2>
 * {@code FilePendingLog.rebase} stages a replacement log, fsyncs it, and renames it into place — one atomic
 * instant — and <em>then</em> writes the header sidecar carrying the commit token. A real power loss can land
 * between those two, leaving the <b>new</b> batch on disk beside the <b>old</b> sidecar.
 *
 * <p>{@link PowerLossLog} counts {@code rebase} as a single durable write, deliberately and correctly: that is a
 * claim about the rename being atomic. The consequence is that <b>the fault model cannot arm into this gap</b> —
 * it is a limit of the model, not only of the code, and it is why this window survived a thirty-seed soak going
 * green. So the state is constructed directly here instead: do the rebase, then put the sidecar back the way it
 * was, which is byte-for-byte what a cut at that instant leaves behind.
 *
 * <h2>What the fix is</h2>
 * The token is written <em>inside</em> the file the rename swaps, in the same stamp that already carried the base
 * version, so the batch, its base and its token change at one instant. The sidecar remains for the paths that do
 * not go through a rebase, and {@code writeHeader} retires the stamp first so the newer of the two always wins —
 * an ordering the class already relied on for the base version and now relies on for the token.
 */
class PowerLossBetweenRenameAndSidecarTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");

    private static List<AbstractOperation> batch(String value) {
        return List.of(new AttributeOperation(BOOK, "title", null, value));
    }

    /**
     * Reads the header through a log that is closed again immediately.
     *
     * <p>Opening one to read a header and leaving it open is the leak {@code NoLeakedPendingLogHandles} exists
     * for: on Windows the next rebase renames a replacement over the very file this handle is on.
     */
    private static PendingLogHeader headerOf(Path dir) {
        FilePendingLog reader = new FilePendingLog(dir, true);
        try {
            return reader.readHeader();
        } finally {
            reader.close();
        }
    }

    /** The bytes of the header sidecar, so a test can put back exactly what a cut would have left. */
    private static byte[] sidecar(Path dir) throws Exception {
        return Files.readAllBytes(dir.resolve("header"));
    }

    private static void restoreSidecar(Path dir, byte[] bytes) throws Exception {
        RebaseWindow.cutAfterTheRename(dir, bytes); // the old sidecar, and the stamp the rebase had not yet retired
    }

    /**
     * The defect this closes: a committed batch is swapped out, the machine dies before the sidecar is updated,
     * and the stale token is then offered for a batch it was never minted for. The server would answer "already
     * committed" and the client would drop work that never landed.
     */
    @Test
    void aStaleSidecarTokenDoesNotOutliveTheBatchItWasMintedFor(@TempDir Path dir) throws Exception {
        FilePendingLog log = new FilePendingLog(dir, true);
        log.rebase(batch("first"), "p", VersionId.of("v1"), "token-for-the-first-batch");
        byte[] beforeTheCut = sidecar(dir); // the sidecar as it stands with the old token in it

        // The confirmation of that batch: a new batch, a new base, and NO token — the state confirmCommitted
        // writes. Then the machine dies after the rename and before the sidecar is rewritten.
        log.rebase(batch("second"), "p", VersionId.of("v2"), null);
        restoreSidecar(dir, beforeTheCut);

        PendingLogHeader recovered = headerOf(dir);

        assertEquals(VersionId.of("v2"), recovered.baseVersion(),
                "the base comes from the stamp inside the swapped file, which is what made this survivable at all");
        assertNull(recovered.commitToken(),
                "and so must the token: the sidecar still names the token of a batch that is no longer on disk, "
                        + "and offering it would have the server answer 'already committed' for work that never "
                        + "landed");
        log.close(); // the test's own handle, released before the temp dir is torn down
    }

    /** The token a rebase DOES carry is readable back, or the fix would trade one failure for another. */
    @Test
    void aTokenCarriedByTheRebaseIsRecovered(@TempDir Path dir) throws Exception {
        FilePendingLog log = new FilePendingLog(dir, true);
        log.rebase(batch("first"), "p", VersionId.of("v7"), "the-live-token");

        PendingLogHeader recovered = headerOf(dir);

        assertEquals(VersionId.of("v7"), recovered.baseVersion());
        assertEquals("the-live-token", recovered.commitToken(), "a live token must survive its own rebase");
        log.close(); // the test's own handle, released before the temp dir is torn down
    }

    /**
     * A log stamped by the older code carried the base and no token field. It must keep reading back the way it
     * always did — from the sidecar — rather than being treated as "the stamp says there is no token".
     */
    @Test
    void aLegacyStampWithoutATokenFieldStillDefersToTheSidecar(@TempDir Path dir) throws Exception {
        FilePendingLog log = new FilePendingLog(dir, true);
        log.rebase(batch("first"), "p", VersionId.of("v3"), "sidecar-token");

        // Rewrite the stamp body the way the previous format wrote it: the base version alone, no separator.
        byte[] old = Files.readAllBytes(dir.resolve("pending.log"));
        byte[] base = "v3".getBytes(StandardCharsets.UTF_8);
        java.nio.ByteBuffer rebuilt = java.nio.ByteBuffer.allocate(old.length);
        rebuilt.putInt(-1).putInt(base.length).put(base);
        int consumed = 8 + java.nio.ByteBuffer.wrap(old, 4, 4).getInt();
        rebuilt.put(old, consumed, old.length - consumed);
        Files.write(dir.resolve("pending.log"), java.util.Arrays.copyOf(rebuilt.array(), rebuilt.position()));

        PendingLogHeader recovered = headerOf(dir);

        assertEquals(VersionId.of("v3"), recovered.baseVersion(), "the legacy stamp still answers for the base");
        assertEquals("sidecar-token", recovered.commitToken(),
                "and the token still comes from the sidecar, exactly as it did before the stamp carried one");
        log.close(); // the test's own handle, released before the temp dir is torn down
    }
}
