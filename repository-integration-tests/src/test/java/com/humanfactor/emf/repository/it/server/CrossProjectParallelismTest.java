package com.humanfactor.emf.repository.it.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * Guards the <b>per-project</b> granularity of {@code VersioningEngine}'s snapshot-isolation lock: a commit to one
 * project must not block a commit to another. A blocking provider parks project {@code slow}'s commit inside its
 * {@code append} — so its per-project write lock is held — and while it is parked, a commit to project {@code fast}
 * must still complete. With an engine-wide lock this would deadlock the {@code fast} commit until {@code slow} released;
 * per-project locks let them run in parallel. (Same-project read-vs-write ordering is covered by the torture harness's
 * contention tier; this pins the cross-project independence.)
 */
class CrossProjectParallelismTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("b");
    private static final LogMessage LOG = new LogMessage("t", Instant.ofEpochSecond(1), "c");

    private static Project seed() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(BOOK, "Book"));
        return p;
    }

    private static ChangePackage setTitle(String value) {
        return new ChangePackage(List.of(new AttributeOperation(BOOK, "title", null, value)), LOG);
    }

    @Test
    void aStalledCommitOnOneProjectDoesNotBlockACommitOnAnother() throws Exception {
        CountDownLatch slowEnteredAppend = new CountDownLatch(1); // slow's append reached → it holds slow's write lock
        CountDownLatch releaseSlow = new CountDownLatch(1);       // the test lets slow's append finish
        PersistenceProvider provider = new BlockingAppendProvider("slow", slowEnteredAppend, releaseSlow);
        RepositoryService svc = new RepositoryService(provider);

        VersionId slowBase = svc.share("slow", seed(), LOG).id();
        VersionId fastBase = svc.share("fast", seed(), LOG).id();

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Version> slow = pool.submit(() -> svc.commit("slow", Branch.DEFAULT, slowBase, setTitle("s"), LOG, "o"));
            assertTrue(slowEnteredAppend.await(5, TimeUnit.SECONDS), "the slow commit should reach append and park there");

            // slow is now parked mid-append, holding slow's per-project write lock. A commit on a *different* project
            // must not wait behind it — per-project locks, not one engine-wide lock.
            assertTimeoutPreemptively(Duration.ofSeconds(5),
                    () -> svc.commit("fast", Branch.DEFAULT, fastBase, setTitle("f"), LOG, "o"),
                    "a commit on 'fast' blocked behind a stalled commit on 'slow' — the engine lock is not per-project");

            releaseSlow.countDown();
            Version committed = slow.get(5, TimeUnit.SECONDS);
            assertNotEquals(slowBase, committed.id(), "the released slow commit advanced its own head");
            assertEquals(committed.id(), svc.headOf("slow", Branch.DEFAULT));
        } finally {
            releaseSlow.countDown(); // ensure the slow thread is never left parked if an assertion failed
            pool.shutdownNow();
        }
    }

    /** Delegates to an in-memory provider, but parks {@code append} for one project until released — so a commit to it
     *  stalls while holding that project's engine write lock. Only the abstract methods a plain share/commit exercises
     *  are delegated; the metamodel/catalog defaults are unused here. */
    private static final class BlockingAppendProvider implements PersistenceProvider {
        private final InMemoryPersistenceProvider delegate = new InMemoryPersistenceProvider();
        private final String blockedProject;
        private final CountDownLatch entered;
        private final CountDownLatch release;

        BlockingAppendProvider(String blockedProject, CountDownLatch entered, CountDownLatch release) {
            this.blockedProject = blockedProject;
            this.entered = entered;
            this.release = release;
        }

        @Override
        public void append(String projectId, Version version) {
            if (projectId.equals(blockedProject)) {
                entered.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("interrupted while parked in append", e);
                }
            }
            delegate.append(projectId, version);
        }

        @Override public boolean hasProject(String projectId) { return delegate.hasProject(projectId); }
        @Override public List<String> projectIds() { return delegate.projectIds(); }
        @Override public void createProject(String projectId, Version root) { delegate.createProject(projectId, root); }
        @Override public void remove(String projectId, VersionId id) { delegate.remove(projectId, id); }
        @Override public void deleteProject(String projectId) { delegate.deleteProject(projectId); }
        @Override public Version version(String projectId, VersionId id) { return delegate.version(projectId, id); }
        @Override public List<Version> versions(String projectId) { return delegate.versions(projectId); }
        @Override public int versionCount(String projectId) { return delegate.versionCount(projectId); }
        @Override public List<Branch> branches(String projectId) { return delegate.branches(projectId); }
        @Override public Branch branch(String projectId, String name) { return delegate.branch(projectId, name); }
        @Override public void addBranch(String projectId, Branch branch) { delegate.addBranch(projectId, branch); }
        @Override public void setBranchHead(String projectId, String branchName, VersionId head) {
            delegate.setBranchHead(projectId, branchName, head);
        }
    }
}
