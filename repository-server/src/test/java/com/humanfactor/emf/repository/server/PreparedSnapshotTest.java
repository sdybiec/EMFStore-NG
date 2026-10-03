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

import java.lang.reflect.InvocationTargetException;
import com.humanfactor.emf.repository.server.snapshot.SnapshotPolicy;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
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
     * Counts what the engine asks the provider for, by name.
     *
     * <p>Only the engine's own calls: a {@code default} method reached through the proxy runs against
     * {@code real}, so anything the default itself delegates internally is not counted. That is the
     * measurement wanted here — which question the engine asks, not how a provider chooses to answer it.
     */
    private static PersistenceProvider counting(
            PersistenceProvider real, AtomicInteger versions, AtomicInteger branches) {
        return (PersistenceProvider) Proxy.newProxyInstance(
                PersistenceProvider.class.getClassLoader(),
                new Class<?>[] {PersistenceProvider.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("version")) {
                        versions.incrementAndGet();
                    } else if (method.getName().equals("branchOf")) {
                        branches.incrementAndGet();
                    }
                    try {
                        return method.invoke(real, args);
                    } catch (InvocationTargetException thrownByTheProvider) {
                        throw thrownByTheProvider.getCause();
                    }
                });
    }

    /**
     * <b>Preparing a commit asks for the base's branch, never for the base version.</b>
     *
     * <p>This is the guard on a reported {@code OutOfMemoryError}. {@code prepareSnapshot} needs one field of
     * the base — its branch name, to tell a branch point from an ordinary commit — and used to fetch the whole
     * {@code Version} to read it. A version that carries a snapshot carries the entire project state, so the
     * cost of every commit was proportional to the size of the repository; a first import of a 44,400-file
     * music library died inside {@code readProject} on its ninth commit.
     *
     * <p>Asserted by counting rather than by timing, because the defect is not slowness. The engine either
     * asks for a whole version here or it does not, and a heap is a poor place to find out which.
     */
    @Test
    void preparingACommitNeverFetchesTheBaseVersion() {
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        AtomicInteger versions = new AtomicInteger();
        AtomicInteger branches = new AtomicInteger();
        VersioningEngine engine = new VersioningEngine(counting(store, versions, branches), 1);
        engine.share("p", library("Dune"), LOG);
        engine.commit("p", Branch.DEFAULT, retitle("Dune", "Dune 2"), LOG);
        VersionId head = engine.requireBranch("p", Branch.DEFAULT).head();
        Project base = engine.resolve("p", head);
        versions.set(0);
        branches.set(0);

        engine.prepareSnapshot("p", Branch.DEFAULT, head, base, retitle("Dune 2", "Dune 3"));

        assertEquals(0, versions.get(), "prepareSnapshot fetched a whole Version");
        assertEquals(1, branches.get(), "prepareSnapshot did not ask for the base's branch");
    }

    /**
     * <b>Advancing the base stores exactly what copying it would have stored.</b>
     *
     * <p>The copy is a whole project in memory on every commit that stores a snapshot, and
     * {@code RepositoryService.commit} never reads the base again — so it hands the object over instead.
     * What must not change is the stored state or its digest, and a digest that described a different state
     * would certify itself to every client that verifies against it.
     *
     * <p>Both arms run the same history against the same interval, and the base is asserted to have been
     * advanced rather than left alone — otherwise an implementation that quietly copied after all would pass
     * the agreement half and give back nothing.
     */
    @Test
    void advancingTheBaseStoresWhatCopyingItWouldHave() {
        // Two stores, one history, one interval: the comparison is between the two preparation paths and
        // not between two fixtures. What is asserted is the stored digest, which is the only thing a client
        // ever verifies against.
        InMemoryPersistenceProvider copying = new InMemoryPersistenceProvider();
        VersioningEngine byCopying = new VersioningEngine(copying, 1);
        byCopying.share("p", library("Dune"), LOG);
        VersionId copyHead = byCopying.requireBranch("p", Branch.DEFAULT).head();
        Project copiedBase = byCopying.resolve("p", copyHead);
        Version copied = byCopying.commit("p", Branch.DEFAULT, retitle("Dune", "Dune 2"), LOG,
                byCopying.prepareSnapshot("p", Branch.DEFAULT, copyHead, copiedBase,
                        retitle("Dune", "Dune 2")));

        InMemoryPersistenceProvider advancing = new InMemoryPersistenceProvider();
        VersioningEngine byAdvancing = new VersioningEngine(advancing, 1);
        byAdvancing.share("p", library("Dune"), LOG);
        VersionId advanceHead = byAdvancing.requireBranch("p", Branch.DEFAULT).head();
        Project advancedBase = byAdvancing.resolve("p", advanceHead);
        Version advanced = byAdvancing.commit("p", Branch.DEFAULT, retitle("Dune", "Dune 2"), LOG,
                byAdvancing.prepareSnapshotAdvancing("p", Branch.DEFAULT, advanceHead, advancedBase,
                        retitle("Dune", "Dune 2")));

        assertNotNull(advanced.snapshot(), "the interval of 1 makes every commit a snapshot");
        assertEquals(copied.snapshot().stateDigest(), advanced.snapshot().stateDigest(),
                "advancing the base stored a different state from copying it");
        assertEquals(ProjectDigest.of(library("Dune 2")), advanced.snapshot().stateDigest(),
                "and neither agrees with the canonicaliser");
        // The saving itself, asserted rather than assumed: an implementation that quietly copied after all
        // would pass the agreement above and give back none of the memory it was written for.
        assertEquals(ProjectDigest.of(library("Dune 2")), ProjectDigest.of(advancedBase),
                "the base was not advanced, so nothing was handed over and nothing was saved");
        assertEquals(ProjectDigest.of(library("Dune")), ProjectDigest.of(copiedBase),
                "and prepareSnapshot still owes its own caller an untouched object");
        // And the capture itself does not copy. Snapshot.of deep-copies on the way in, because its argument may
        // be live project state -- so advancing the base and then handing it to that would have moved the copy
        // one frame down rather than removing it, and the saving this method exists for would have been zero.
        // Snapshot.capturing is the engine's own path: the state it hands over is one it resolved and will not
        // touch again. stateOwned reads it back without the copy that state() makes.
        assertSame(advancedBase, advanced.snapshot().stateOwned(),
                "the capture copied the state, so advancing the base saved nothing");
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
        // The explicit null is what keeps this arm an in-lock arm. The four-argument overload now prepares on
        // the caller's behalf, so writing it that way would compare the prepared path against itself — a
        // control arm that quietly became a second treatment arm, which is how a comparison reports agreement
        // it never tested.
        InMemoryPersistenceProvider inLockStore = new InMemoryPersistenceProvider();
        VersioningEngine inLock = new VersioningEngine(inLockStore, 3);
        inLock.share("p", library("Dune"), LOG);
        inLock.commit("p", Branch.DEFAULT, retitle("Dune", "Dune 2"), LOG, null);
        inLock.commit("p", Branch.DEFAULT, retitle("Dune 2", "Dune 3"), LOG, null);
        Version inLockSnapshotVersion = inLock.commit("p", Branch.DEFAULT, retitle("Dune 3", "Dune 4"), LOG, null);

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
        inLock.commit("p", Branch.DEFAULT, retitle("Dune", "Dune 2"), LOG, null);
        inLock.commit("p", Branch.DEFAULT, retitle("Dune 2", "Dune 3"), LOG, null);
        inLockStore.reads = 0;
        inLock.commit("p", Branch.DEFAULT, retitle("Dune 3", "Dune 4"), LOG, null); // snapshot lands here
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

    /**
     * <b>A reader is excluded during the in-lock capture and is not during the prepared one.</b> This is the
     * claim the whole change is about, asserted without timing anything.
     *
     * <p>The provider fires a hook on the first version read of the commit — which is inside the write lock on
     * the in-lock path, and inside the <em>read</em> lock on the prepared one. The hook starts a reader and
     * waits: if the capture holds the exclusive lock the reader cannot get in, and if it does not, the reader
     * walks straight through. The two-second bound is only there so a blocked reader ends the test instead of
     * hanging it; nothing is measured and no threshold decides the answer.
     *
     * <p>It covers the convenience overload specifically, because that is the one this commit rewired. The
     * counting test above shows the resolve left {@code commit}; this shows it left the exclusive section,
     * which is a different statement and the one that matters to a waiting client.
     */
    @Test
    void aReaderIsExcludedByTheInLockCaptureAndNotByThePreparedOne() throws Exception {
        assertTrue(readerBlockedDuringFirstRead(true),
                "the in-lock path is supposed to hold the write lock across the capture; if a reader got "
                        + "through, this test is no longer observing the thing it compares against");
        assertFalse(readerBlockedDuringFirstRead(false),
                "a reader was excluded during the prepared path's capture, so the convenience overload is "
                        + "still capturing inside the write lock — the wiring did not take");
    }

    /** Commits once and reports whether a reader could get in while the snapshot was being read. */
    private boolean readerBlockedDuringFirstRead(boolean inLock) throws Exception {
        GateProvider store = new GateProvider();
        VersioningEngine engine = new VersioningEngine(store, 1); // every version snapshots
        engine.share("p", library("Dune"), LOG);

        java.util.concurrent.atomic.AtomicBoolean blocked = new java.util.concurrent.atomic.AtomicBoolean();
        store.armOnce(() -> {
            java.util.concurrent.atomic.AtomicBoolean gotIn = new java.util.concurrent.atomic.AtomicBoolean();
            java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
            Thread reader = new Thread(() -> {
                started.countDown();
                engine.versionCount("p");
                gotIn.set(true);
            }, "reader");
            reader.setDaemon(true);
            reader.start();
            try {
                started.await(5, java.util.concurrent.TimeUnit.SECONDS);
                reader.join(2_000);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            // Read the verdict here, not after the commit returns: by then the lock is released and a reader
            // that was blocked throughout would have completed, reporting itself as never blocked.
            blocked.set(!gotIn.get());
        });

        ChangePackage cp = retitle("Dune", "Dune 2");
        if (inLock) {
            engine.commit("p", Branch.DEFAULT, cp, LOG, null);
        } else {
            engine.commit("p", Branch.DEFAULT, cp, LOG);
        }
        assertTrue(store.fired, "the hook never fired, so this run observed nothing at all");
        return blocked.get();
    }

    /**
     * <b>Preparing a commit that will store no snapshot costs a lookup, not a materialisation.</b>
     *
     * <p>This is the regression the convenience overload could easily have been: {@code append} only resolves
     * where a snapshot lands, so a self-preparing {@code commit} that resolved unconditionally would add a full
     * materialisation to the four commits in five that snapshot nothing at the default interval — paying a
     * large new cost on the common path to remove an old one from the rare path. That is not an improvement,
     * it is a different regression, and it would be invisible to every other test here because the stored
     * result would be identical.
     */
    @Test
    void preparingACommitThatStoresNoSnapshotDoesNotResolve() {
        int nullPath = readsForFourthCommit(false);
        int preparedPath = readsForFourthCommit(true);
        int preparedAtASnapshot = readsForFifthCommit();

        assertTrue(preparedPath <= nullPath + 2,
                "a non-snapshot commit read " + preparedPath + " versions when prepared and " + nullPath
                        + " when not: preparing is supposed to ask whether a snapshot is due before resolving "
                        + "anything, and a difference this size means it resolved regardless");
        assertTrue(preparedAtASnapshot > preparedPath,
                "the snapshot-landing commit read " + preparedAtASnapshot + " versions and the non-snapshot one "
                        + preparedPath + ". They should differ — if preparing costs the same either way, either "
                        + "it never resolves (and no snapshot is being captured) or it always does");
    }

    /** Reads issued by the commit that lands on v4 — not a snapshot version at interval 5. */
    private int readsForFourthCommit(boolean prepared) {
        CountingProvider store = new CountingProvider();
        VersioningEngine engine = new VersioningEngine(store, 5);
        engine.share("p", library("Dune"), LOG);
        engine.commit("p", Branch.DEFAULT, retitle("Dune", "Dune 2"), LOG, null);
        engine.commit("p", Branch.DEFAULT, retitle("Dune 2", "Dune 3"), LOG, null);
        engine.commit("p", Branch.DEFAULT, retitle("Dune 3", "Dune 4"), LOG, null);
        store.reads = 0;
        ChangePackage cp = retitle("Dune 4", "Dune 5");
        Version v4 = prepared
                ? engine.commit("p", Branch.DEFAULT, cp, LOG)
                : engine.commit("p", Branch.DEFAULT, cp, LOG, null);
        assertEquals(null, v4.snapshot(), "v4 does not snapshot at interval 5, which is what this measures");
        return store.reads;
    }

    /** Reads issued by the commit that lands on v5 — a snapshot version at interval 5, prepared. */
    private int readsForFifthCommit() {
        CountingProvider store = new CountingProvider();
        VersioningEngine engine = new VersioningEngine(store, 5);
        engine.share("p", library("Dune"), LOG);
        String[] titles = {"Dune", "Dune 2", "Dune 3", "Dune 4", "Dune 5"};
        for (int i = 0; i < 4; i++) {
            engine.commit("p", Branch.DEFAULT, retitle(titles[i], titles[i + 1]), LOG, null);
        }
        store.reads = 0;
        Version v5 = engine.commit("p", Branch.DEFAULT, retitle("Dune 5", "Dune 6"), LOG);
        assertNotNull(v5.snapshot(), "v5 snapshots at interval 5");
        return store.reads;
    }

    /** Runs a hook on the first version read after arming — the seam that shows which lock is held. */
    /**
     * The interval changes between the prepare and the append, and the version still gets its snapshot (D-212).
     *
     * <p>The two sides compute "is a snapshot due here" independently — {@code pendingFor} outside the write
     * lock and {@code snapshotDue} inside it — and {@code PreparedSnapshot.describes} compares the project,
     * branch, base and sequence but <b>not whether a snapshot is carried</b>. So when they disagree at the same
     * sequence, {@code describes} is satisfied and the commit took {@code prepared.snapshot()}, which was
     * {@code null}: a version that was due a snapshot got none, with no warning logged and nothing counted.
     *
     * <p>The disagreement is reachable rather than theoretical: the interval is per-project and an operator can
     * change it at runtime through {@code AdminControlApi.snapshotInterval}, so a change landing between the two
     * reads is exactly this. It is simulated here by a policy that answers 3 then 1, which is the smallest thing
     * that puts the two sides in disagreement at one sequence.
     *
     * <p><b>The symptom is silence</b>, which is why this needed a test rather than a review: every later
     * resolve replays further than it should, and nothing in the system measures replay depth against what the
     * policy asked for. Reverting {@code append}'s {@code hasSnapshot()} condition fails the two assertions
     * below and nothing else in this suite.
     */
    @Test
    void aPreparedValueThatCarriesNoSnapshotWhenOneIsDueFallsBackRatherThanStoringNothing() {
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        AtomicInteger asked = new AtomicInteger();
        // First answer 3 (the prepare: seq 1 % 3 != 0, so nothing is due); then 1 (the append: always due).
        SnapshotPolicy changingUnderneath = projectId -> asked.getAndIncrement() == 0 ? 3 : 1;
        VersioningEngine engine = new VersioningEngine(store, changingUnderneath);
        engine.share("p", library("Dune"), LOG);

        VersionId head = engine.requireBranch("p", Branch.DEFAULT).head();
        Project base = engine.resolve("p", head);
        ChangePackage cp = retitle("Dune", "Dune 2");
        VersioningEngine.PreparedSnapshot prepared = engine.prepareSnapshot("p", Branch.DEFAULT, head, base, cp);
        assertFalse(prepared.hasSnapshot(),
                "the fixture is only meaningful if the prepare decided no snapshot was due");

        Version v1 = engine.commit("p", Branch.DEFAULT, cp, LOG, prepared);

        assertNotNull(v1.snapshot(),
                "append said a snapshot was due here, so one must be stored — taking the prepared null would "
                        + "lose it silently");
        assertEquals(ProjectDigest.of(library("Dune 2")), v1.snapshot().stateDigest(),
                "and the snapshot stored must describe this commit's state");
        assertEquals(1, engine.preparedSnapshotFallbacks(),
                "a prepared value that could not be used is a fallback, and the counter is the only thing that "
                        + "would ever say so");
    }

    private static final class GateProvider extends CountingProvider {

        private Runnable hook;
        volatile boolean fired;

        void armOnce(Runnable hook) {
            this.hook = hook;
        }

        @Override
        public Version version(String projectId, VersionId id) {
            Runnable once = hook;
            if (once != null) {
                hook = null;
                fired = true;
                once.run();
            }
            return super.version(projectId, id);
        }
    }

    /** Counts version reads, so "the resolve moved out of the commit" is observable rather than argued. */
    private static class CountingProvider implements PersistenceProvider {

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
