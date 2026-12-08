package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A rebase's batch and its base version are recovered as the pair that were written, never one of each.
 *
 * <h2>The state this is about</h2>
 * A rebase re-expresses the pending batch against a new head, so the two stop being independent facts. Written as
 * two durable steps — replace the batch, then move the base — a power loss lands between them and leaves the
 * merged batch paired with the pre-merge base. That is not a harmless intermediate: the client resumes believing a
 * rebased batch belongs at the old base, its commit is refused for a stale base, it merges a second time, and the
 * history that results no longer inverts to base. Traced end to end as open finding&nbsp;#5 in the torture harness design note, where the
 * adversarial power-cut soak failed 7 seeds in 30 and the plain one 3, and both went to 0 once the pair became one
 * atomic step.
 *
 * <h2>Why the crash is staged rather than injected</h2>
 * The interesting instant is <em>inside</em> {@code FilePendingLog.rebase}, between the rename that swaps the log
 * and the header write that follows it — and the whole point of the fix is that the rename is indivisible, so
 * there is nothing there to interrupt. What a power loss in that window actually leaves behind is a sidecar that
 * never caught up, and that state can be produced exactly: do the rebase, then put the old sidecar bytes back.
 * No fault injector is involved, so the test measures the store's own contract rather than a model of a crash.
 *
 * <p>Deliberately not written through {@code PowerLossLog} either, and that is worth saying because it was tried
 * first. The decorator counts a forwarded {@code rebase} as <b>one</b> durable write — which is true, but true
 * <em>because</em> the store makes it one. Remove the store's implementation and the decorator goes on counting
 * one, so the fault can never land in the window the defect lives in and the test passes over a broken store. A
 * fault model that assumes the fix cannot falsify it.
 */
class RebasePairsBatchWithBaseTest {

    private static final String P = "proj";
    private static final ModelElementId BOOK = ModelElementId.fromString("book");

    private static final VersionId BEFORE = VersionId.of("v0");
    private static final VersionId HEAD = VersionId.of("v1");

    @Test
    void aRebaseWhoseHeaderWriteIsLostStillRecoversAtTheRebasedBase(@TempDir Path dir) throws IOException {
        List<AbstractOperation> merged =
                List.of(new AttributeOperation(BOOK, "title", "theirs", "mine"));

        FilePendingLog log = new FilePendingLog(dir, true);
        log.writeHeader(P, BEFORE, null);
        byte[] sidecarBeforeTheRebase = Files.readAllBytes(dir.resolve("header"));

        log.rebase(merged, P, HEAD, null);
        log.close();

        // The power loss: the rename landed, the header write that follows it did not.
        RebaseWindow.cutAfterTheRename(dir, sidecarBeforeTheRebase);

        FilePendingLog recovered = new FilePendingLog(dir, true);
        try {
            assertEquals(merged, recovered.readAll(),
                    "the rebase's batch did not survive, so this says nothing about which base it pairs with");
            assertEquals(HEAD, recovered.readHeader().baseVersion(),
                    "the log holds the batch the merger re-recorded against " + HEAD + ", and recovery paired it "
                            + "with " + BEFORE + " — the base the client was on before the merge. That client "
                            + "resumes believing a rebased batch belongs at a stale base, is refused for it, and "
                            + "merges a second time; a second merge over an already-merged batch commits an "
                            + "operation the incoming span already applied a second time, into permanent history "
                            + "where the accepted chain stops inverting to base. The batch and the base have to "
                            + "change in one indivisible step, which is what the log's own stamp is for.");
        } finally {
            recovered.close();
        }
    }

    /**
     * Anti-vacuity: the stamp must not simply answer for every read, or it would freeze the base at the last
     * rebase and every ordinary commit afterwards would recover behind.
     *
     * <p>Built through a cut in the rebase window. A rebase now retires its own stamp once its sidecar is written
     * (2026-12-08), so after a rebase that <em>completed</em> no stamp is left for a header write to retire, and this
     * test would pass whether or not {@code writeHeader} retires one. A stamp is still live after a cut inside the
     * window, and a log opened outside the workspace store — which finishes the rebase on open — reads on with it.
     */
    @Test
    void anOrdinaryHeaderWriteAfterARebaseIsTheOneThatAnswers(@TempDir Path dir) throws IOException {
        FilePendingLog log = new FilePendingLog(dir, true);
        log.writeHeader(P, BEFORE, null);
        byte[] sidecarBeforeTheRebase = Files.readAllBytes(dir.resolve("header"));
        log.rebase(List.of(new AttributeOperation(BOOK, "title", "theirs", "mine")), P, HEAD, null);
        log.close();
        RebaseWindow.cutAfterTheRename(dir, sidecarBeforeTheRebase);

        log = new FilePendingLog(dir, true);
        assertEquals(HEAD, log.readHeader().baseVersion(), "the live stamp answers, as it should in the window");
        log.writeHeader(P, VersionId.of("v2"), null); // a confirmed commit moves the base on
        log.close();

        FilePendingLog recovered = new FilePendingLog(dir, true);
        try {
            assertEquals(VersionId.of("v2"), recovered.readHeader().baseVersion(),
                    "a stamp left live after a later header write answers with the base some earlier rebase swapped "
                            + "in, so the client recovers behind every time it commits");
        } finally {
            recovered.close();
        }
    }
}
