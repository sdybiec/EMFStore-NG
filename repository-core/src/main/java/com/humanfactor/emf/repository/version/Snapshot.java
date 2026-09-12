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
     * The captured state <em>without</em> copying — valid only when the caller owns this snapshot exclusively, e.g. a
     * just-deserialized snapshot that is discarded immediately afterwards. Skips the deep copy {@link #state()} makes,
     * which for a large project (tens of thousands of elements) is a second full graph allocation. Prefer
     * {@link #state()} anywhere the snapshot may be shared or reused.
     */
    public Project stateOwned() {
        return state;
    }
}
