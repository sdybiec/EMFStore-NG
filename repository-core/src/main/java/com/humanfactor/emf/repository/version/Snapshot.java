package com.humanfactor.emf.repository.version;

import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.Project;

import java.io.Serializable;

/**
 * A full project state attached to some versions for fast checkout (spec §4.3, §6.2).
 * The state is deep-copied in and out so a snapshot never aliases live project state.
 *
 * <h2>Every captured snapshot carries its state digest</h2>
 * This is where <b>option B</b> of {@code docs/design/detecting-model-drift.md} lands: the snapshot policy already
 * decides where full state exists, so digesting here costs a canonicalise-and-hash over state that is <em>already
 * in hand</em> and adds nothing to the commit critical section — the per-project row every node serialises on.
 *
 * <p>It is computed in {@link #of} rather than offered as a separate call on purpose. A digest that a caller has
 * to remember to attach is a digest that is missing wherever somebody forgot, and "some snapshots have one" is a
 * far worse contract than either "all do" or "none do". A snapshot captured by this class cannot exist without
 * one.
 *
 * <p>{@link #restored} is the exception, and the only one: a snapshot read back from storage keeps the digest that
 * was stored beside it, and blobs written before this existed have none. {@link #stateDigest()} is therefore
 * {@code null} for those, which is a fact about the stored history rather than a failure — and it is why a client
 * that wants a digest for an old version asks the server to compute one (option C) instead of trusting a blank.
 */
public final class Snapshot implements Serializable {

    private static final long serialVersionUID = 1L;

    private final Project state;
    private final String stateDigest;

    private Snapshot(Project state, String stateDigest) {
        this.state = state;
        this.stateDigest = stateDigest;
    }

    /** Captures a snapshot from the given project (deep-copied), digesting the copy that is kept. */
    public static Snapshot of(Project project) {
        Project captured = project.copy();
        return new Snapshot(captured, ProjectDigest.of(captured));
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
     * The digest of this snapshot's state, or {@code null} when it was restored from a blob that predates them.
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
