package com.humanfactor.emf.repository.it.client;

import com.humanfactor.emf.repository.cli.LocalServer;
import com.humanfactor.emf.repository.client.workspace.SyncNotConvergedException;
import com.humanfactor.emf.repository.client.workspace.SyncRetry;
import com.humanfactor.emf.repository.client.workspace.WorkspaceProject;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import com.humanfactor.emf.repository.client.workspace.WorkspaceSdk;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Many writers on one project all land their work through {@code push}, because it waits between attempts.
 *
 * <h2>What this pins, and why it is not a benchmark</h2>
 * The benchmark suite measured the failure this prevents at scale: with 100 clients on one project and a retry
 * loop that did not wait, <b>98 of them landed nothing</b> — each contender's retry invalidated by whichever peer
 * won the race, and every contender re-asking instantly. That measurement lives in a gated benchmark because it
 * needs the width to be dramatic.
 *
 * <p>This is the ungated residue: small enough to run on every build, large enough that the difference between
 * waiting and not is visible. It exists because the fix — {@code WorkspaceProject.push} backing off between
 * attempts — is one line of policy that a future simplification could quietly remove, and the failure it prevents
 * appears only under concurrency, which is exactly the kind of regression that reaches a release.
 *
 * <p>The anti-vacuity control is {@link #theBackoffIsOnThePathAtThisWidth}, which requires that {@code push}
 * actually pauses at this width — otherwise the convergence assertion would pass with the waiting removed. It is
 * <em>not</em> an A/B comparison against the old shape; that was tried first and cannot work at a width an
 * ungated test can afford, for the reasons recorded on that method.
 */
class ContendedPushConvergenceTest {

    private static final ModelElementId DOC = ModelElementId.fromString("doc-1");
    private static final int WRITERS = 12;
    private static final int EDITS_EACH = 3;

    private Project seed() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(DOC, "Doc"));
        return p;
    }

    /**
     * Every writer lands every edit under the default policy.
     *
     * <p>Asserted as "all of them", not "most": the point of a retry budget generous enough to matter is that a
     * contended save is slow rather than lost, and a client that gives up under ordinary contention is the defect.
     */
    @Test
    void everyWriterLandsEveryEditWhenPushWaitsBetweenAttempts(@TempDir Path root) throws Exception {
        Outcome outcome = race(root, SyncRetry.defaults());
        assertEquals(WRITERS * EDITS_EACH, outcome.landed(),
                "a contended push must be slow, not lost: " + outcome.landed() + " of " + (WRITERS * EDITS_EACH)
                        + " edits landed and " + outcome.gaveUp() + " writer(s) exhausted the retry budget. The "
                        + "pending work is still local in that case, but a client that gives up under ordinary "
                        + "contention will look to its user exactly like one that lost the edit");
        assertEquals(0, outcome.gaveUp(), "no writer should have exhausted its budget at this width");
    }

    /**
     * The backoff is actually reached under this load — the anti-vacuity control.
     *
     * <p>Without this, the test above is green whether or not {@code push} waits at all, and the policy it exists
     * to guard could be deleted with nothing noticing. Measured here: twelve writers on one project make
     * {@code push} back off dozens of times, so the loop under test is genuinely exercised rather than being a
     * path this load never enters.
     *
     * <h2>Why there is no A/B comparison against the old shape</h2>
     * The obvious control — run the same load through {@link SyncRetry#immediateAttempts} and require it to do
     * worse — was written first and does not work. At twelve writers on an in-memory server the spinning shape
     * <em>also</em> lands everything; the failure that motivated this work needed 100 clients before it became
     * dramatic, and it lives in a gated benchmark for that reason. Comparing wait counts is worse than useless,
     * since the immediate shape never waits <em>by construction</em> and would "win" every time.
     *
     * <p>An ungated test cannot show that difference without becoming slow and scheduler-dependent. So this file
     * pins the two things it honestly can — the work converges, and the backoff is on the path — and leaves the
     * magnitude to the benchmark that can afford to measure it.
     */
    @Test
    void theBackoffIsOnThePathAtThisWidth(@TempDir Path root) throws Exception {
        Outcome outcome = race(root, SyncRetry.defaults());
        assertTrue(outcome.waits() > 0,
                "push never backed off across " + WRITERS + " concurrent writers, so this load does not contend "
                        + "for head at all and the convergence test beside it would pass with the waiting removed "
                        + "— which is the regression this file exists to catch");
    }

    /** @param waits how many times {@code push} actually paused — the proof the policy is on the path. */
    private record Outcome(int landed, int gaveUp, int waits) {}

    /** Runs {@link #WRITERS} concurrent writers against one shared project under {@code retry}. */
    private Outcome race(Path root, SyncRetry policy) throws Exception {
        java.util.concurrent.atomic.AtomicInteger waits = new java.util.concurrent.atomic.AtomicInteger();
        final SyncRetry retry = policy.withSleeper(d -> {
            waits.incrementAndGet();
            Thread.sleep(Math.max(0, d.toMillis()));
        });
        Files.createDirectories(root);
        try (LocalServer server = LocalServer.inMemory().start()) {
            // Every workspace is bound and closed at the end of the run. Chained off `openWorkspace(...)` they
            // were unreachable, so each writer left a pending-log handle open — WRITERS of them per test.
            List<WorkspaceSdk> workspaces = new ArrayList<>();
            WorkspaceSdk ownerWorkspace = server.openWorkspace(Files.createDirectories(root.resolve("owner")));
            workspaces.add(ownerWorkspace);
            ownerWorkspace.shareProject(LocalServer.SERVER_ID, "notes", "notes", seed());

            List<WorkspaceProject> writers = new ArrayList<>(WRITERS);
            for (int i = 0; i < WRITERS; i++) {
                WorkspaceSdk writerWorkspace =
                        server.openWorkspace(Files.createDirectories(root.resolve("w" + i)));
                workspaces.add(writerWorkspace);
                writers.add(writerWorkspace.checkoutProject(LocalServer.SERVER_ID, "notes", "notes"));
            }

            AtomicInteger landed = new AtomicInteger();
            AtomicInteger gaveUp = new AtomicInteger();
            CountDownLatch go = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(WRITERS);
            try {
                List<Future<?>> futures = new ArrayList<>(WRITERS);
                for (int i = 0; i < WRITERS; i++) {
                    int who = i;
                    WorkspaceProject project = writers.get(i);
                    futures.add(pool.submit(() -> {
                        go.await();
                        for (int edit = 0; edit < EDITS_EACH; edit++) {
                            // Each writer edits its own feature, so what is contended is the project's head and
                            // not the merge — a collision here would confound "I lost the race" with "my edit
                            // conflicted", which is a different subject with its own tests.
                            project.edit(rec -> rec.setAttribute(DOC, "w" + who, "v"));
                            try {
                                project.push("w" + who, WorkspaceProject.DEFAULT_MERGE_POLICY, retry);
                                landed.incrementAndGet();
                            } catch (SyncNotConvergedException busy) {
                                gaveUp.incrementAndGet();
                                return null;
                            }
                        }
                        return null;
                    }));
                }
                go.countDown();
                for (Future<?> f : futures) {
                    f.get(120, TimeUnit.SECONDS);
                }
            } finally {
                pool.shutdownNow();
            }
            workspaces.forEach(WorkspaceSdk::close);
            return new Outcome(landed.get(), gaveUp.get(), waits.get());
        }
    }
}
