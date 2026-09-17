package com.humanfactor.emf.repository.it.client;

import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.client.workspace.SyncNotConvergedException;
import com.humanfactor.emf.repository.client.workspace.SyncRetry;
import com.humanfactor.emf.repository.client.workspace.SyncWait;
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
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The wait reports reach a caller from a <b>real</b> refusal, not from a hand-made one.
 *
 * <p>The unit tests drive {@code SyncRetry.Budget} directly, which proves the reporting mechanism and proves
 * nothing about whether the production loop is wired to it. That gap matters here more than usual: the value of
 * this feature is entirely in the wiring — every field it reports was already being computed, and the defect it
 * fixes is that nobody passed them on. A green mechanism with an unwired loop would be the same defect with a
 * test in front of it.
 *
 * <p>So this holds the project's sync lock for real, the way {@code CookbookTest} does, and watches what a
 * waiting client says while it waits.
 */
class SyncWaitReachesTheCallerTest {

    private static final ModelElementId DOC = ModelElementId.fromString("doc-1");

    /** A one-element seed, built here rather than widening the cookbook's package-private fixture for a test. */
    private static InMemoryProject seed() {
        InMemoryProject project = new InMemoryProject();
        InMemoryModelElement doc = new InMemoryModelElement(DOC, "Doc");
        doc.setAttribute("title", "draft");
        project.addElement(doc);
        return project;
    }

    @Test
    void aClientWaitingOnAHeldLockSaysWhoItIsWaitingFor(@TempDir Path a, @TempDir Path b) {
        try (LocalServer server = LocalServer.inMemory().start();
             WorkspaceSdk holderWorkspace = server.openWorkspace(a);
             WorkspaceSdk myWorkspace = server.openWorkspace(b)) {
            holderWorkspace.shareProject(LocalServer.SERVER_ID, "notes", "notes", seed());
            WorkspaceProject mine = myWorkspace.checkoutProject(LocalServer.SERVER_ID, "notes", "notes");
            mine.edit(rec -> rec.setAttribute(DOC, "title", "my edit"));

            List<SyncWait> heard = new CopyOnWriteArrayList<>();
            SyncRetry watched = SyncRetry.defaults()
                    .withDeadline(Duration.ofMillis(400))
                    .withBackoff(Duration.ofMillis(10), Duration.ofMillis(40))
                    .reportingWaitsTo(heard::add);

            // Held across the whole attempt — a holder that released would leave a moved head instead, which is
            // the mistake CookbookTest records making when it first drove this case.
            LockToken held = server.service().acquireLock("notes", "holder");
            try {
                assertThrows(SyncNotConvergedException.class, () -> mine.syncWhenFree("my edit", watched),
                        "the lock was held for the whole budget, so the sync cannot converge");
            } finally {
                server.service().releaseLock("notes", held);
            }

            assertFalse(heard.isEmpty(), "a client that waited said nothing — the loop is not wired to the report");
            SyncWait first = heard.get(0);
            assertEquals(SyncWait.Reason.LOCK_HELD, first.reason(),
                    "waiting on a held lock must not be reported as a moved head: the user's options differ");
            assertEquals("sync", first.operation());
            assertEquals("notes", first.localName());
            assertTrue(first.attempt() >= 1, "the attempt number is carried");
            assertTrue(first.describe().startsWith("waiting for "), first.describe());

            // Ascending attempt numbers, because "still waiting" and "waiting again" read differently to someone
            // watching, and a report that always said attempt 1 would be indistinguishable from a stuck client.
            for (int i = 1; i < heard.size(); i++) {
                assertTrue(heard.get(i).attempt() > heard.get(i - 1).attempt(),
                        "attempts climb across the wait: " + heard);
            }
        }
    }

    /**
     * The give-up message and the live reports describe the same holder in the same words.
     *
     * <p>They are produced in two different files, and the one a user reads most is the one maintained least
     * because it only appears after something has already gone wrong. One composer, asserted from both ends.
     */
    @Test
    void theGiveUpMessageAgreesWithWhatTheWaitsSaid(@TempDir Path a, @TempDir Path b) {
        try (LocalServer server = LocalServer.inMemory().start();
             WorkspaceSdk holderWorkspace = server.openWorkspace(a);
             WorkspaceSdk myWorkspace = server.openWorkspace(b)) {
            holderWorkspace.shareProject(LocalServer.SERVER_ID, "notes", "notes", seed());
            WorkspaceProject mine = myWorkspace.checkoutProject(LocalServer.SERVER_ID, "notes", "notes");
            mine.edit(rec -> rec.setAttribute(DOC, "title", "my edit"));

            List<SyncWait> heard = new CopyOnWriteArrayList<>();
            SyncRetry watched = SyncRetry.defaults()
                    .withDeadline(Duration.ofMillis(300))
                    .withBackoff(Duration.ofMillis(10), Duration.ofMillis(40))
                    .reportingWaitsTo(heard::add);

            LockToken held = server.service().acquireLock("notes", "holder");
            SyncNotConvergedException gaveUp;
            try {
                gaveUp = assertThrows(SyncNotConvergedException.class,
                        () -> mine.syncWhenFree("my edit", watched));
            } finally {
                server.service().releaseLock("notes", held);
            }

            assertFalse(heard.isEmpty(), "no wait was reported, so there is nothing to compare the give-up with");

            // Compared on PHRASING, not on the reading. The first version of this assertion required the two
            // strings to be equal and failed with "30s left" against "29s left" — which is both of them right:
            // one composer, called a third of a second apart, over a lease that is counting down. An assertion
            // that pins a clock reading taken at another moment is testing the clock.
            String holder = heard.get(0).holder();
            assertEquals("holder", holder, "the refusal named who holds the lock");
            assertTrue(String.valueOf(gaveUp.getMessage()).contains(holder + ", whose lease has "),
                    "the give-up names the holder in the waits' words: '" + gaveUp.getMessage() + "'");
            assertTrue(heard.get(0).describe().contains(holder + ", whose lease has "),
                    "and so do the waits: '" + heard.get(0).describe() + "'");
        }
    }
}
