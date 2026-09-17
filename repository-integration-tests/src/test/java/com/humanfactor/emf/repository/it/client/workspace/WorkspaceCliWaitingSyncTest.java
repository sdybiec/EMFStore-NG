package com.humanfactor.emf.repository.it.client.workspace;

import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.client.workspace.WorkspaceCli;
import com.humanfactor.emf.repository.client.workspace.WorkspaceSdk;
import com.humanfactor.emf.repository.cli.LocalServer;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The CLI's {@code sync --wait}: it waits, it says so while it waits, and an interrupt stops it cleanly.
 *
 * <h2>Why this could not be a unit test of the flag</h2>
 * The three things worth proving are all about wiring, and each has a way of looking built while doing nothing.
 * A flag that parses and then calls plain {@code sync} refuses on the first refusal and returns a status the
 * test could easily accept. A wait nobody can see is the defect §6b was written about, and a reporter bound to
 * a sink that never fires reads exactly like one bound correctly. And a stop is the sharpest of the three,
 * because the wrong wiring does not fail — it reports the user's own request as a sync that <em>did not
 * converge</em>, which is a passing command with a false answer in it.
 *
 * <p>So this holds the project's lock for real and drives the CLI's own command string.
 */
class WorkspaceCliWaitingSyncTest {

    private static final ModelElementId DOC = ModelElementId.fromString("doc-1");

    @AfterEach
    void clearAnyInterruptThisTestSet() {
        // The interrupt case below leaves the flag set on purpose. Left behind it would make the next test in
        // this JVM see a stop nobody asked for — which is the failure mode Cancellation.onInterrupt's javadoc
        // says it must never produce, arriving through the back door of a dirty fixture.
        Thread.interrupted();
    }

    private static InMemoryProject seed() {
        InMemoryProject project = new InMemoryProject();
        InMemoryModelElement doc = new InMemoryModelElement(DOC, "Doc");
        doc.setAttribute("title", "draft");
        project.addElement(doc);
        return project;
    }

    @Test
    void withoutTheFlagASyncRefusesImmediatelyAndWithItTheSyncWaitsAndLands(@TempDir Path a, @TempDir Path b) {
        try (LocalServer server = LocalServer.inMemory().start()) {
            WorkspaceSdk holderWorkspace = server.openWorkspace(a);
            holderWorkspace.shareProject(LocalServer.SERVER_ID, "notes", "notes", seed());
            WorkspaceSdk sdk = server.openWorkspace(b);
            sdk.checkoutProject(LocalServer.SERVER_ID, "notes", "notes")
                    .edit(rec -> rec.setAttribute(DOC, "title", "my edit"));
            List<String> said = new ArrayList<>();
            WorkspaceCli cli = new WorkspaceCli(sdk).reportingTo(said::add);

            LockToken held = server.service().acquireLock("notes", "holder");
            String refused = cli.execute("sync notes my edit");
            assertTrue(refused.startsWith("error:"), "without --wait a held lock is refused at once: " + refused);
            assertTrue(said.isEmpty(), "and nothing waited, so nothing was announced: " + said);

            // Released on another thread while the CLI is already waiting: the flag has to survive a refusal
            // and come back, which is the whole of what syncWhenFree does and the plain command cannot.
            Thread release = new Thread(() -> {
                try {
                    Thread.sleep(150);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
                server.service().releaseLock("notes", held);
            });
            release.start();

            String waited = cli.execute("sync notes my edit --wait --deadline 20");

            assertTrue(waited.startsWith("sync notes: ") && !waited.contains("error"),
                    "the waiting form landed once the lock was free: " + waited);
            assertFalse(said.isEmpty(), "a CLI that waited silently is the defect the wait report exists for");
            assertTrue(said.get(0).contains("waiting for holder"),
                    "and it named who it was waiting for: " + said.get(0));
            sdk.close();
            holderWorkspace.close();
        }
    }

    /**
     * An interrupt during the wait is the command line's stop button, and it must not read as a failure.
     *
     * <p>The interrupt is delivered from inside the wait report, which is exactly where a host's interrupt
     * lands in practice — the reporting call runs on the syncing thread immediately before it sleeps, so this
     * reproduces "the user pressed Ctrl-C while it was waiting" without a second thread and without a race.
     */
    @Test
    void interruptingTheWaitIsReportedAsAStopAndLeavesTheEditPending(@TempDir Path a, @TempDir Path b) {
        try (LocalServer server = LocalServer.inMemory().start()) {
            WorkspaceSdk holderWorkspace = server.openWorkspace(a);
            holderWorkspace.shareProject(LocalServer.SERVER_ID, "notes", "notes", seed());
            WorkspaceSdk sdk = server.openWorkspace(b);
            sdk.checkoutProject(LocalServer.SERVER_ID, "notes", "notes")
                    .edit(rec -> rec.setAttribute(DOC, "title", "my edit"));
            WorkspaceCli cli = new WorkspaceCli(sdk)
                    .reportingTo(line -> Thread.currentThread().interrupt());

            LockToken held = server.service().acquireLock("notes", "holder");
            String stopped;
            try {
                // A deadline far longer than this test would tolerate: if the stop did not work, the command
                // waits two minutes and then reports the wrong thing. It cannot pass by timing out.
                stopped = cli.execute("sync notes my edit --wait --deadline 120");
            } finally {
                Thread.interrupted();
                server.service().releaseLock("notes", held);
            }

            assertTrue(stopped.startsWith("stopped: "), "a stop must not be printed as an error: " + stopped);
            assertTrue(stopped.contains("while waiting to retry"), stopped);
            assertTrue(stopped.contains("the next sync carries it"),
                    "and it says what is still true, which is the half the user has to believe: " + stopped);

            // The sentence above, checked rather than trusted: the same edit lands as soon as the lock is free.
            assertEquals("sync notes: SYNCED", cli.execute("sync notes my edit"));
            sdk.close();
            holderWorkspace.close();
        }
    }

    /** The flags are not part of the commit message, which is what {@code rest(line, from, flags)} is for. */
    @Test
    void theWaitFlagsDoNotLeakIntoTheCommitMessage(@TempDir Path a, @TempDir Path b) {
        try (LocalServer server = LocalServer.inMemory().start()) {
            WorkspaceSdk holderWorkspace = server.openWorkspace(a);
            holderWorkspace.shareProject(LocalServer.SERVER_ID, "notes", "notes", seed());
            WorkspaceSdk sdk = server.openWorkspace(b);
            sdk.checkoutProject(LocalServer.SERVER_ID, "notes", "notes")
                    .edit(rec -> rec.setAttribute(DOC, "title", "my edit"));
            WorkspaceCli cli = new WorkspaceCli(sdk);

            assertEquals("sync notes: SYNCED", cli.execute("sync notes tidy up --wait --deadline 5"));

            String history = String.join("\n", server.service().getHistory("notes", Branch.DEFAULT).stream()
                    .filter(v -> v.changePackage() != null)
                    .map(v -> String.valueOf(v.changePackage().logMessage())).toList());
            assertTrue(history.contains("tidy up"), "the message is there: " + history);
            assertFalse(history.contains("--wait") || history.contains("--deadline") || history.contains(" 5"),
                    "and the flags are not, nor the deadline's value: " + history);
            sdk.close();
            holderWorkspace.close();
        }
    }
}
