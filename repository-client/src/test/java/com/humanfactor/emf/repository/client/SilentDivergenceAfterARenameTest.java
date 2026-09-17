package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * What renaming over a held pending log actually does on POSIX — the evidence for
 * {@link PendingLogHeldElsewhereException} being thrown rather than logged.
 *
 * <h2>Why this test exists</h2>
 * The new check turns a sequence that <em>succeeds</em> on Linux into a hard failure, which is a change worth
 * justifying with a measurement rather than an argument. The claim being tested is that the success was never
 * success: after the rename the outgoing file is unlinked with the other holder's descriptor still on it, so that
 * holder appends into a file with no name and reads back the batch from before the swap. The edits recorded
 * through it are gone at the next restart, and nothing anywhere reports that.
 *
 * <p>That is strictly worse than an exception, so the check does not break a working program — it makes an already
 * broken one say so on the platform where the breakage is invisible.
 *
 * <h2>Deliberately below the guard</h2>
 * Driven against {@link DurablePendingLog} and a raw {@code Files.move}, not through {@code FilePendingLog}, whose
 * whole job now is to refuse this. A test of what the guard prevents cannot run through the guard.
 *
 * <p>It is skipped only when the platform <b>refuses the rename</b>, and that is decided by attempting it rather
 * than by reading an OS name: on Windows the move throws and there is no divergence to demonstrate, because the
 * failure this class is about has already happened.
 */
class SilentDivergenceAfterARenameTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");

    private static AbstractOperation op(String value) {
        return new AttributeOperation(BOOK, "title", null, value);
    }

    @Test
    void aHandleHeldAcrossARenameRecordsIntoAFileNothingWillEverRead(@TempDir Path dir) throws IOException {
        Path live = dir.resolve("pending.log");
        Path replacement = dir.resolve("pending.log.rewriting");

        // The holder that is never closed — the second ProjectSpace, in the shape the defect keeps arriving in.
        DurablePendingLog stranded = new DurablePendingLog(live, true);
        stranded.append(op("recorded-before-the-swap"));

        DurablePendingLog staged = new DurablePendingLog(replacement, true);
        staged.append(op("swapped-in"));
        staged.close();

        try {
            Files.move(replacement, live, StandardCopyOption.ATOMIC_MOVE);
        } catch (AccessDeniedException refusedByThePlatform) {
            stranded.close();
            Assumptions.abort("this platform refuses the rename outright (" + refusedByThePlatform.getMessage()
                    + "), so there is no silent divergence here to measure — which is the entire asymmetry that "
                    + "made this class a Windows-only failure for three rounds");
            return;
        }

        // The stranded holder goes on working, successfully, against nothing.
        stranded.append(op("recorded-after-the-swap"));
        assertEquals(List.of(op("recorded-before-the-swap"), op("recorded-after-the-swap")), stranded.readAll(),
                "no error is reported to the holder: it appends and reads back its own writes exactly as before");
        stranded.close();

        DurablePendingLog reopened = new DurablePendingLog(live, true);
        try {
            List<AbstractOperation> survived = reopened.readAll();
            assertEquals(List.of(op("swapped-in")), survived,
                    "the file that carries the project's name holds only what the rename put there");
            assertNotEquals(true, survived.contains(op("recorded-after-the-swap")),
                    "and the operation the other space recorded after the swap is not in it. That edit was "
                            + "acknowledged to its caller and is gone at the next restart, with nothing logged — "
                            + "which is why the rename is now refused instead of performed");
        } finally {
            reopened.close();
        }
    }
}
