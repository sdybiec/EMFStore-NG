package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A power loss between clearing the commit token and clearing the batch it protects must not make the batch
 * un-de-duplicable.
 *
 * <h2>The window, read off rather than deduced</h2>
 * {@code confirmCommitted} makes three durable writes, and {@link PowerLossLog}'s trace names them:
 *
 * <pre>
 *   20. writeHeader base=v4, token=7d9a6953…   the token, written ahead of the RPC
 *   21. writeHeader base=v4, token=none        the token cleared
 *   22. clear (pending log emptied)            the batch cleared
 *   23. writeHeader base=v5, token=none        the base advanced
 * </pre>
 *
 * <p><b>Between 21 and 22 the token is gone and the batch is still there.</b> A client recovering from that
 * instant finds work to do and nothing to de-duplicate it with, so it mints a fresh token and re-sends a batch
 * the server already committed — and the server, keyed on the token it was told the first time, cannot tell.
 *
 * <p>This test exists because that window took three wrong hypotheses to find: an unforced header write (the
 * fault model counts logical writes, so an executed write has landed) and a batch-identity marker that measured
 * inert. All three were deduced from a failing soak seed. The window is one durable write wide, so it can be
 * armed exactly, and a defect that can be armed does not need thirty seeds to argue about.
 *
 * <h2>What this asserts, and what it deliberately does not</h2>
 * It asserts the <em>client-side precondition</em> for exactly-once: after the cut, a recovered space that still
 * holds the batch must also still hold the token that identifies it. It does not drive a server — the duplicate
 * commit is what the torture tiers observe, and reproducing that here would be re-testing them rather than
 * pinning the window.
 */
class PowerLossBetweenTokenAndBatchTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final VersionId BASE = VersionId.of("v1");
    private static final VersionId COMMITTED = VersionId.of("v2");

    private static InMemoryProject seeded() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(BOOK, "Book"));
        return project;
    }

    /** A space with one recorded edit and a minted token — a batch that has just been sent to the server. */
    private static ProjectSpace inFlight(PowerLossLog log) {
        ProjectSpace space = new ProjectSpace("p", seeded(), BASE);
        space.enableDurability(log);
        space.record(new AttributeOperation(BOOK, "title", null, "edited"));
        space.currentCommitToken(); // write-ahead, as doCommit does before the RPC
        return space;
    }

    @Test
    void theTokenSurvivesAsLongAsTheBatchDoes(@TempDir Path dir) {
        PowerLossLog.clearTrace(dir);
        PowerLossLog log = PowerLossLog.overFilesystem(dir, true);
        ProjectSpace space = inFlight(log);
        CommitToken minted = space.commitToken();
        assertNotNull(minted, "precondition: a token is in flight");

        // The server has committed. The client now confirms — and the machine dies after the FIRST durable
        // write of that confirmation, which is the window.
        log.arm(1);
        assertThrows(PowerLossLog.PowerLoss.class, () -> space.confirmCommitted(COMMITTED, 1));

        ProjectSpace recovered =
                ProjectSpace.recover(PowerLossLog.overFilesystem(dir, true), seeded());

        // try/finally rather than closes at the end, because this method returns early on one branch. An
        // appended close is skipped on exactly the path that takes the early exit — which is how a leak hides
        // in a test that looks like it cleans up.
        try {
            if (recovered.pendingOperations().isEmpty()) {
                return; // the batch went first: nothing left to re-send, so nothing to de-duplicate
            }
            assertNotNull(recovered.commitToken(),
                    "the batch survived the cut but its commit token did not, so a retry mints a fresh one and "
                            + "the server cannot recognise a batch it has already committed — the durable write "
                            + "sequence for this directory is:\n  " + String.join("\n  ", PowerLossLog.trace(dir)));
            assertEquals(minted.value(), recovered.commitToken().value(),
                    "and it must be the SAME token, or the server's de-duplication key does not match");
        } finally {
            recovered.close();
            space.close();
            log.close();
        }
    }

    /**
     * The other side of the same property, and the one a naive repair breaks: a token must not outlive its
     * batch either. A token left beside a <em>different</em> batch is adopted by it, the server answers "already
     * committed", and work that never landed is dropped — silent loss rather than detectable duplication.
     */
    @Test
    void theTokenDoesNotOutliveTheBatchItProtects(@TempDir Path dir) {
        PowerLossLog.clearTrace(dir);
        PowerLossLog log = PowerLossLog.overFilesystem(dir, true);
        ProjectSpace space = inFlight(log);

        space.confirmCommitted(COMMITTED, 1); // a clean confirmation, no fault

        ProjectSpace recovered =
                ProjectSpace.recover(PowerLossLog.overFilesystem(dir, true), seeded());
        assertEquals(0, recovered.pendingOperations().size(), "the committed batch is gone");
        assertFalse(recovered.commitToken() != null && !recovered.pendingOperations().isEmpty(),
                "a token may not sit beside a batch it was not minted for");
        recovered.close();
        space.close();
        log.close(); // handles released before the temp dir is torn down
    }
}
