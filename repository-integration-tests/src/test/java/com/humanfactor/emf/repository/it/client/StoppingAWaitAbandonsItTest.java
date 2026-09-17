package com.humanfactor.emf.repository.it.client;

import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.client.progress.Cancellation;
import com.humanfactor.emf.repository.client.progress.OperationAbandoned;
import com.humanfactor.emf.repository.client.progress.SafePoint;
import com.humanfactor.emf.repository.client.workspace.SyncNotConvergedException;
import com.humanfactor.emf.repository.client.workspace.SyncRetry;
import com.humanfactor.emf.repository.client.workspace.WorkspaceProject;
import com.humanfactor.emf.repository.cli.LocalServer;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.client.workspace.WorkspaceSdk;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Stopping a real wait, on a really held lock, and checking that what the user was told is true.
 *
 * <h2>What the unit tests cannot say</h2>
 * {@code SyncRetryStopsBetweenAttemptsTest} drives {@code Budget.pause} directly, so it proves the throw and
 * proves nothing about the two claims that actually reach a user:
 *
 * <ul>
 *   <li><b>The stop is not laundered into a failure.</b> Both retry loops answer a {@code pause} that returns
 *       false by breaking out into {@code recordRetriesExhausted} and {@code SyncNotConvergedException}. A stop
 *       that took that path would tell the user their sync <em>did not converge</em> — a misreport of a thing
 *       they asked for — and count a retry exhaustion that never happened. Only the loop can show which
 *       exception a caller sees.</li>
 *   <li><b>The local work survives it.</b> {@link SafePoint#BETWEEN_RETRY_ATTEMPTS} promises the edit is
 *       untouched and the next sync carries it. That is a claim about the pending log, and it is the half a
 *       user has to believe, so it is asserted by making the next sync actually carry it.</li>
 * </ul>
 */
class StoppingAWaitAbandonsItTest {

    private static final ModelElementId DOC = ModelElementId.fromString("doc-1");

    private static InMemoryProject seed() {
        InMemoryProject project = new InMemoryProject();
        InMemoryModelElement doc = new InMemoryModelElement(DOC, "Doc");
        doc.setAttribute("title", "draft");
        project.addElement(doc);
        return project;
    }

    @Test
    void stoppingAHeldLockWaitAbandonsItAndTheNextSyncCarriesTheEdit(@TempDir Path a, @TempDir Path b) {
        try (LocalServer server = LocalServer.inMemory().start();
             WorkspaceSdk holderWorkspace = server.openWorkspace(a);
             WorkspaceSdk myWorkspace = server.openWorkspace(b)) {
            holderWorkspace.shareProject(LocalServer.SERVER_ID, "notes", "notes", seed());
            WorkspaceProject mine = myWorkspace.checkoutProject(LocalServer.SERVER_ID, "notes", "notes");
            mine.edit(rec -> rec.setAttribute(DOC, "title", "my edit"));

            // Pressed on the first wait, which is where a user watching a contended sync would press it.
            AtomicBoolean pressed = new AtomicBoolean();
            Cancellation button = pressed::get;
            SyncRetry stoppable = SyncRetry.defaults()
                    // A deadline long enough that expiry cannot be what ended this. If the stop did not work,
                    // the test hangs for ten seconds and then fails on the exception type — it does not pass.
                    .withDeadline(Duration.ofSeconds(10))
                    .withBackoff(Duration.ofMillis(10), Duration.ofMillis(40))
                    .reportingWaitsTo(wait -> pressed.set(true))
                    .stoppableBy(button);

            LockToken held = server.service().acquireLock("notes", "holder");
            try {
                OperationAbandoned stopped = assertThrows(OperationAbandoned.class,
                        () -> mine.syncWhenFree("my edit", stoppable),
                        "a stopped wait must not arrive as SyncNotConvergedException: the budget did not run "
                                + "out, the user stopped it, and those are different things to be told");
                assertEquals(SafePoint.BETWEEN_RETRY_ATTEMPTS, stopped.safePoint());
            } finally {
                server.service().releaseLock("notes", held);
            }

            // The other half of what the safe point promises: nothing was undone, so the same edit lands as soon
            // as the lock is free. Without this, "your local work is untouched" is a sentence, not a property.
            assertNotNull(mine.syncWhenFree("my edit", SyncRetry.defaults()).version(),
                    "the edit the user stopped waiting for is still pending and still commits");
        }
    }
}
