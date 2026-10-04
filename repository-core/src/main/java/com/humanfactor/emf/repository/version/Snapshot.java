package com.humanfactor.emf.repository.version;

import com.humanfactor.emf.repository.model.Project;

import java.io.Serializable;

/**
 * A full project state attached to some versions for fast checkout (spec §4.3, §6.2).
 * The state is deep-copied in and out so a snapshot never aliases live project state.
 *
 * <h2>A snapshot can carry its state digest, and this class never computes one</h2>
 * <b>Option B</b> of {@code docs/design/detecting-model-drift.md} digests where snapshots land, because the
 * snapshot policy has already decided full state exists there — so the cost is a canonicalise-and-hash over state
 * already in hand, with no extra materialisation.
 *
 * <p><b>This used to claim "nothing lands on the commit critical section", and that was false.</b> Having the
 * state in hand is not the same as the work being free, and "no extra materialisation" is not the same as "not on
 * the critical section": {@code VersioningEngine.append} ran the canonicalise-and-hash inside the project's
 * exclusive write lock, so at every snapshot version it excluded that project's readers for the duration —
 * measured at around 239&nbsp;ms on a 30,292-element project, against a 43.7&nbsp;ms commit critical section. The
 * engine now captures and digests through {@code VersioningEngine.prepareSnapshot} <em>before</em> taking the
 * lock, and only the append itself is exclusive. The sentence is kept here, corrected, because a comment that
 * asserts the absence of a cost is exactly what stops the next reader from looking for it.
 *
 * <p>The digest is <b>supplied</b> rather than computed here, and the reason is a hard constraint rather than a
 * preference. This class is copied into the browser build and transpiled by J2CL, which has no
 * {@code MessageDigest}: a {@code Snapshot} that hashed its own state could not exist in the browser tier at all.
 * The first version of this did compute it here, on the argument that a digest a caller must remember to attach
 * is one that will be missing wherever somebody forgot — and {@code BrowserSourceClosureTest} refused it, which
 * is the same parity obligation §4 of that note describes, arriving as a build failure instead of a paragraph.
 *
 * <p>So the invariant moved rather than being abandoned: every snapshot <em>the versioning engine captures</em>
 * carries a digest, which is asserted where the engine is. Here, {@code null} is a legitimate answer and means
 * exactly one thing — nobody attached one — which is why a client wanting a digest for such a version asks the
 * server to compute one (option C) instead of reading a blank as agreement.
 */
public final class Snapshot implements Serializable {

    private static final long serialVersionUID = 1L;

    private final Project state;
    private final String stateDigest;

    private Snapshot(Project state, String stateDigest) {
        this.state = state;
        this.stateDigest = stateDigest;
    }

    /** Captures a snapshot from the given project (deep-copied), with no state digest attached. */
    public static Snapshot of(Project project) {
        return new Snapshot(project.copy(), null);
    }

    /**
     * Captures a snapshot and attaches the digest of the state being captured.
     *
     * <p>The caller computes it because this module cannot: see the class note. The engine is the one production
     * caller, and it passes {@code ProjectDigest.of} over the same state it is capturing — so "the digest
     * describes the state stored beside it" is a property of that one call site, and is asserted there rather
     * than assumed here.
     */
    public static Snapshot of(Project project, String stateDigest) {
        return new Snapshot(project.copy(), stateDigest);
    }

    /**
     * Captures a snapshot of a state the caller <b>owns and will not touch again</b>, without copying it.
     *
     * <p>{@link #of(Project, String)} deep-copies because its argument may be live project state, and a snapshot
     * that aliased live state would change under whoever held it. The versioning engine's state is not live: it
     * resolved a base nobody else holds and advanced it to the state this commit stores, and it hands that object
     * over and never reads it again. For that caller the copy is a second full graph allocation buying nothing.
     *
     * <p>It is worth saying what this is worth, because the measurement is the reason it exists. A governed commit
     * on a large project used to hold up to five whole copies at once — the resolved base, the base version decoded
     * to read one string out of it, the conformance copy, the prepare's copy, and this one. A reported 44,400-file
     * first import ran out of heap on its ninth commit. Removing the decode, sharing one state between conformance
     * and the prepare, and this: five down to one, which is the resolved base itself.
     *
     * <p>The same reasoning as {@link #restored}, arriving from the other end: there, a just-deserialised graph
     * nobody else holds; here, a just-computed one. {@link #stateOwned()} is the matching read.
     */
    public static Snapshot capturing(Project state, String stateDigest) {
        return new Snapshot(state, stateDigest);
    }

    /**
     * Rebuilds a snapshot read back from storage, keeping the digest stored with it — {@code null} for a blob
     * written before digests existed.
     *
     * <p>Does <b>not</b> copy, and does not recompute. Both would be pure waste on this path: the caller has just
     * deserialised a fresh graph that nothing else holds, and recomputing would charge every read of every stored
     * version for a value that was already computed once at capture. That is the same reasoning
     * {@link #stateOwned()} exists for, arriving at the other end of the same journey.
     */
    public static Snapshot restored(Project state, String stateDigest) {
        return new Snapshot(state, stateDigest);
    }

    /**
     * The digest of this snapshot's state, or {@code null} when none was attached — a snapshot captured without
     * one, or one restored from a blob written before digests existed.
     *
     * <p>Never recomputed lazily. A getter that quietly did a canonicalise-and-hash would turn a history listing
     * of a long-lived project into one hash per snapshotted version, on a path whose whole purpose is to be
     * cheaper than materialising state.
     */
    public String stateDigest() {
        return stateDigest;
    }

    /** A fresh, independent copy of the captured state. */
    public Project state() {
        return state.copy();
    }

    /**
     * The captured state <em>without</em> copying.
     *
     * <p>Skips the deep copy {@link #state()} makes, which for a large project is a second full graph —
     * measured at 91% of a blob encode's allocation, 838 bytes an element, 5.2× the blob it produces.
     *
     * <p><b>The precondition is that the caller only reads.</b> Exclusive ownership is one way to have that and
     * was the way this method was first described — a just-deserialized snapshot discarded immediately
     * afterwards — but it is not the only way, and describing it that way kept the encoder paying for a copy it
     * had no use for. A reader that will not mutate the project, and will not retain it past the snapshot, may
     * take this whatever else holds the snapshot: {@code BinaryVersionCodec.writeVersion} is the canonical
     * such caller, and it is why this method's cost matters.
     *
     * <p>Prefer {@link #state()} anywhere the state is handed to something that will change it — a resolve
     * does, which is why {@code VersioningEngine.baseStateOf} keeps the copy on its eager path and
     * {@code SnapshotCache} depends on it.
     */
    public Project stateOwned() {
        return state;
    }
}
