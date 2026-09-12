package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Capturing and digesting a snapshot outside the project's write lock</b> — the correctness half of that
 * change. {@code CommitLockHoldBenchmarkTest} is the other half and measures what it buys.
 *
 * <h2>What has to be true for this to be a safe optimisation</h2>
 * Option B's digest was computed inside {@code append}, which runs under the per-project <em>write</em> lock, so
 * at every snapshot version a project's readers were excluded for the length of a canonicalise-and-hash — around
 * 239&nbsp;ms on the 30,292-element dataset against a 43.7&nbsp;ms commit critical section. The work is a pure
 * function of a state nobody else can change, so it does not need the lock at all; it now happens before the
 * caller enters it.
 *
 * <p>Moving work out of a critical section is exactly the kind of change that is correct in the common case and
 * wrong in the race, so the tests below are mostly about the race and about the one thing that must never
 * change: <b>the stored digest describes the state stored beside it.</b> A version whose digest belongs to a
 * different state is worse than a version with no digest, because it would certify itself to every client that
 * verifies against it — the feature reporting agreement precisely where it should report drift.
 */
class PreparedSnapshotTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");

    private static Project library(String title) {
        InMemoryProject p = new InMemoryProject();
        ModelElement book = ModelElement.create(ModelElementId.fromString("b1"), "Book");
        book.setAttribute("title", title);
        p.addElement(book);
        return p;
    }

    private static ChangePackage retitle(String from, String to) {
        List<AbstractOperation> ops = List.of(
                new AttributeOperation(ModelElementId.fromString("b1"), "title", from, to));
        return new ChangePackage(ops, LOG);
    }

    /**
     * A change on a <em>different</em> feature from {@link #retitle}, so it commutes with a pending retitle and
     * survives into the following version. The staleness test needs that: an interloper whose effect is
     * overwritten leaves the stale snapshot coincidentally equal to the real state.
     */
    private static ChangePackage setAuthor() {
        List<AbstractOperation> ops = List.of(
                new AttributeOperation(ModelElementId.fromString("b1"), "author", null, "Herbert"));
        return new ChangePackage(ops, LOG);
    }

    private static Project libraryWithAuthor(String title) {
        InMemoryProject p = new InMemoryProject();
        ModelElement book = ModelElement.create(ModelElementId.fromString("b1"), "Book");
        book.setAttribute("title", title);
        book.setAttribute("author", "Herbert");
        p.addElement(book);
        return p;
    }

    /** Commits through the prepared path exactly as {@code RepositoryService} does. */
    private static Version commitPrepared(VersioningEngine engine, String projectId, ChangePackage cp) {
        VersionId head = engine.requireBranch(projectId, Branch.DEFAULT).head();
        Project base = engine.resolve(projectId, head);
        VersioningEngine.PreparedSnapshot prepared =
                engine.prepareSnapshot(projectId, Branch.DEFAULT, head, base, cp);
        return engine.commit(projectId, Branch.DEFAULT, cp, LOG, prepared);
    }

    /**
     * The digest a prepared commit stores is <b>bit-identical</b> to the one the in-lock path stores, which is
     * the whole safety claim: this is a scheduling change, not a change to what is recorded.
     *
     * <p>Both arms run the same history against the same interval, so the comparison is between two paths and
     * not between two fixtures. Asserting each against {@code ProjectDigest.of} as well matters — two paths that
     * agreed with each other and disagreed with the canonicaliser would pass a paths-agree test and store a
     * value no client could ever reproduce.
     */
    @Test
    void theStoredDigestIsTheOneTheInLockPathWouldHaveStored() {
        InMemoryPersistenceProvider inLockStore = new InMemoryPersistenceProvider();
        VersioningEngine inLock = new VersioningEngine(inLockStore, 3);
        inLock.share("p", library("Dune"), LOG);
        inLock.commit("p", Branch.DEFAULT, retitle("Dune", "Dune 2"), LOG);
        inLock.commit("p", Branch.DEFAULT, retitle("Dune 2", "Dune 3"), LOG);
        Version inLockSnapshotVersion = inLock.commit("p", Branch.DEFAULT, retitle("Dune 3", "Dune 4"), LOG);

        InMemoryPersistenceProvider preparedStore = new InMemoryPersistenceProvider();
        VersioningEngine prepared = new VersioningEngine(preparedStore, 3);
        prepared.share("p", library("Dune"), LOG);
        commitPrepared(prepared, "p", retitle("Dune", "Dune 2"));
        commitPrepared(prepared, "p", retitle("Dune 2", "Dune 3"));
        Version preparedSnapshotVersion = commitPrepared(prepared, "p", retitle("Dune 3", "Dune 4"));

        assertEquals("v3", inLockSnapshotVersion.id().value());
        assertEquals("v3", preparedSnapshotVersion.id().value());
        assertNotNull(inLockSnapshotVersion.snapshot(), "v3 is a snapshot at interval 3");
        assertNotNull(preparedSnapshotVersion.snapshot(), "v3 is a snapshot at interval 3");

        String expected = ProjectDigest.of(library("Dune 4"));
        assertEquals(expected, inLockSnapshotVersion.snapshot().stateDigest());
        assertEquals(expected, preparedSnapshotVersion.snapshot().stateDigest(),
                "the prepared path must store the digest the canonicaliser produces, not merely one the "
                        + "in-lock path also produces");
        assertEquals(0, prepared.preparedSnapshotFallbacks(), "nothing raced, so nothing should have fallen back");
    }

    /**
     * A prepared snapshot that no longer describes the commit being appended is <b>discarded</b>, the snapshot is
     * recaptured in-lock, and the fallback is counted.
     *
     * <p>This is the race the optimisation creates: preparation reads the sequence, releases the lock, and
     * something else appends before the commit does. Here that is staged deterministically — prepare for the
     * commit at v3, then let another commit take v3, so the prepared value is one version stale by the time it
     * arrives.
     *
     * <p><b>Interval 1, and the reason is not convenience.</b> Written first at interval 3, this test failed
     * with a fallback count of zero — and the code was right. The interloper pushes this commit to v4, which
     * does not snapshot at interval 3, so {@code append} never looks at the prepared value at all. That says
     * something worth keeping about the race: it can only bite a commit that <em>lands on</em> a snapshot
     * version, which at the default interval is one commit in five of the ones that lose the race. Interval 1
     * makes every version a snapshot and so makes the window always open.
     *
     * <p>The assertion that matters is not that a counter moved. It is that the version which ends up at v4
     * carries the digest of <b>v4's state</b>. Trusting the stale snapshot would store a state missing the
     * interloper's edit, and its digest: internally consistent, undetectable by any test that only checks the
     * digest matches the snapshot beside it, and wrong.
     *
     * <p><b>The interloper edits a different feature, and the first version of this fixture did not.</b> It had
     * the interloper retitle too, so the prepared snapshot's state and v4's real state were both
     * {@code {title: "Dune 4"}} — identical. Injecting "trust the stale value" then failed only on the counter,
     * which is how the weakness showed: the state assertions could not tell the two apart, so they were
     * verifying nothing. The interloper now sets {@code author}, whose effect survives into v4, and the same
     * injection fails on the digest.
     *
     * <p><b>And it fails on the resolved state first, which is the sharper finding.</b> {@code resolve}
     * materialises from the nearest ancestor snapshot, so a stale snapshot is not merely a mislabelled digest —
     * it becomes <em>what the server serves as that version's state</em>. Every checkout and every update span
     * computed from it would carry the interloper's edit silently dropped. That is why the identity check is in
     * {@code append} rather than being left to the caller to get right.
     */
    @Test
    void aStalePreparedSnapshotIsDiscardedRatherThanStored() {
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        VersioningEngine engine = new VersioningEngine(store, 1);
        engine.share("p", library("Dune"), LOG);
        engine.commit("p", Branch.DEFAULT, retitle("Dune", "Dune 2"), LOG);
        engine.commit("p", Branch.DEFAULT, retitle("Dune 2", "Dune 3"), LOG);

        VersionId head = engine.requireBranch("p", Branch.DEFAULT).head();
        Project base = engine.resolve("p", head);
        ChangePackage intended = retitle("Dune 3", "Dune 4");
        VersioningEngine.PreparedSnapshot stale =
                engine.prepareSnapshot("p", Branch.DEFAULT, head, base, intended);
        assertTrue(stale.hasSnapshot(), "v3 is due a snapshot, so preparation should have captured one");

        // Somebody else commits first: the prepared value now describes a version that has been taken. The
        // interloper touches a *different* feature, so its effect survives into v4 — which is what makes the
        // stale snapshot detectably wrong rather than accidentally right. See the note on the fixture below.
        engine.commit("p", Branch.DEFAULT, setAuthor(), LOG);

        Version v4 = engine.commit("p", Branch.DEFAULT, intended, LOG, stale);

        assertEquals("v4", v4.id().value());
        // The digest assertions come before the counter deliberately. With the counter first, injecting "trust
        // the stale value" failed on the counter and stopped — leaving it unknown whether the assertion about
        // the stored state would have caught it. A guard that is only ever reached after a cheaper one has
        // already fired is a guard nobody has tested.
        assertEquals(ProjectDigest.of(libraryWithAuthor("Dune 4")), ProjectDigest.of(engine.resolve("p", v4.id())),
                "the resolved state at v4 carries both the interloper's author and this commit's title");
        // Unconditional, because at interval 1 it always holds. Written as `if (v4.snapshot() != null)` it would
        // read as defensive and behave as optional — an assertion that stops running the moment the fixture
        // changes interval, without failing.
        assertNotNull(v4.snapshot(), "every version snapshots at interval 1");
        assertEquals(ProjectDigest.of(libraryWithAuthor("Dune 4")), v4.snapshot().stateDigest(),
                "a stored digest must describe the state stored beside it, on the fallback path too — storing "
                        + "the stale snapshot here would have put a state without the interloper's author, and "
                        + "its digest, on v4");
        assertEquals(1, engine.preparedSnapshotFallbacks(), "the stale value should have been refused, and said so");
    }

    /**
     * Preparation for a sequence that will not snapshot carries no snapshot, and the commit still works.
     *
     * <p>The result is deliberately not null in that case. A caller that had to decide for itself which commits
     * are worth preparing would need its own copy of the interval arithmetic, and two copies of that decision is
     * precisely how a stored digest comes to belong to a different state than the one stored beside it.
     */
    @Test
    void aCommitThatWillNotSnapshotPreparesNothingAndStillCommits() {
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        VersioningEngine engine = new VersioningEngine(store, 3);
        engine.share("p", library("Dune"), LOG);

        VersionId head = engine.requireBranch("p", Branch.DEFAULT).head();
        Project base = engine.resolve("p", head);
        ChangePackage cp = retitle("Dune", "Dune 2");
        VersioningEngine.PreparedSnapshot prepared = engine.prepareSnapshot("p", Branch.DEFAULT, head, base, cp);

        assertFalse(prepared.hasSnapshot(), "v1 does not snapshot at interval 3");
        Version v1 = engine.commit("p", Branch.DEFAULT, cp, LOG, prepared);
        assertEquals("v1", v1.id().value());
        assertEquals(null, v1.snapshot(), "and no snapshot should have been invented for it");
        assertEquals(0, engine.preparedSnapshotFallbacks(),
                "a no-snapshot-due result is a match, not a miss — counting it as a fallback would make the "
                        + "counter useless for spotting the thing it exists to spot");
    }

    /**
     * Preparation does not mutate the base state it is handed.
     *
     * <p>{@code RepositoryService} resolves the base once, validates against it, and then passes that same object
     * in. Applying the change package to it rather than to a copy would leave the caller holding post-commit
     * state under the name {@code base} — and the next thing that reads it is conformance bookkeeping.
     */
    @Test
    void preparingDoesNotMutateTheCallersBaseState() {
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        VersioningEngine engine = new VersioningEngine(store, 1); // every version snapshots: always captures
        engine.share("p", library("Dune"), LOG);

        VersionId head = engine.requireBranch("p", Branch.DEFAULT).head();
        Project base = engine.resolve("p", head);
        String before = ProjectDigest.of(base);

        engine.prepareSnapshot("p", Branch.DEFAULT, head, base, retitle("Dune", "Dune 2"));

        assertEquals(before, ProjectDigest.of(base), "the caller's base state must come back untouched");
    }

    /**
     * The expensive read is gone from the locked section: a prepared commit issues <b>far fewer provider
     * version reads</b> during {@code commit} than the in-lock path, because the in-lock path resolves the base
     * again — inside the write lock — to capture the snapshot.
     *
     * <p><b>What this is and is not.</b> A provider-read count is a proxy: it shows the resolve moved out of
     * {@code commit}, which is the expensive half, and it is deterministic enough to run in every build. It does
     * <em>not</em> prove the work left the write lock — no count can, since a count says nothing about which
     * lock was held while it happened. That claim belongs to {@code CommitLockHoldBenchmarkTest}, which measures
     * a concurrent reader's stall on both paths. Recorded here so a green test is not read as more than it is.
     */
    @Test
    void thePreparedPathDoesNotResolveAgainInsideTheCommit() {
        CountingProvider inLockStore = new CountingProvider();
        VersioningEngine inLock = new VersioningEngine(inLockStore, 3);
        inLock.share("p", library("Dune"), LOG);
        inLock.commit("p", Branch.DEFAULT, retitle("Dune", "Dune 2"), LOG);
        inLock.commit("p", Branch.DEFAULT, retitle("Dune 2", "Dune 3"), LOG);
        inLockStore.reads = 0;
        inLock.commit("p", Branch.DEFAULT, retitle("Dune 3", "Dune 4"), LOG); // snapshot lands here
        int inLockReads = inLockStore.reads;

        CountingProvider preparedStore = new CountingProvider();
        VersioningEngine prepared = new VersioningEngine(preparedStore, 3);
        prepared.share("p", library("Dune"), LOG);
        commitPrepared(prepared, "p", retitle("Dune", "Dune 2"));
        commitPrepared(prepared, "p", retitle("Dune 2", "Dune 3"));
        VersionId head = prepared.requireBranch("p", Branch.DEFAULT).head();
        Project base = prepared.resolve("p", head);
        ChangePackage cp = retitle("Dune 3", "Dune 4");
        VersioningEngine.PreparedSnapshot value = prepared.prepareSnapshot("p", Branch.DEFAULT, head, base, cp);
        preparedStore.reads = 0;
        prepared.commit("p", Branch.DEFAULT, cp, LOG, value);
        int preparedReads = preparedStore.reads;

        assertTrue(preparedReads < inLockReads,
                "the prepared commit read " + preparedReads + " versions and the in-lock commit "
                        + inLockReads + "; the point of preparing is that the in-lock resolve does not happen");
    }

    /** Counts version reads, so "the resolve moved out of the commit" is observable rather than argued. */
    private static final class CountingProvider implements PersistenceProvider {

        private final InMemoryPersistenceProvider delegate = new InMemoryPersistenceProvider();
        int reads;

        @Override
        public Version version(String projectId, VersionId id) {
            reads++;
            return delegate.version(projectId, id);
        }

        @Override
        public boolean hasProject(String projectId) {
            return delegate.hasProject(projectId);
        }

        @Override
        public List<String> projectIds() {
            return delegate.projectIds();
        }

        @Override
        public void createProject(String projectId, Version root) {
            delegate.createProject(projectId, root);
        }

        @Override
        public void append(String projectId, Version version) {
            delegate.append(projectId, version);
        }

        @Override
        public void remove(String projectId, VersionId id) {
            delegate.remove(projectId, id);
        }

        @Override
        public void deleteProject(String projectId) {
            delegate.deleteProject(projectId);
        }

        @Override
        public List<Version> versions(String projectId) {
            return delegate.versions(projectId);
        }

        @Override
        public int versionCount(String projectId) {
            return delegate.versionCount(projectId);
        }

        @Override
        public List<Branch> branches(String projectId) {
            return delegate.branches(projectId);
        }

        @Override
        public Branch branch(String projectId, String name) {
            return delegate.branch(projectId, name);
        }

        @Override
        public void addBranch(String projectId, Branch branch) {
            delegate.addBranch(projectId, branch);
        }

        @Override
        public void setBranchHead(String projectId, String branchName, VersionId head) {
            delegate.setBranchHead(projectId, branchName, head);
        }
    }
}
