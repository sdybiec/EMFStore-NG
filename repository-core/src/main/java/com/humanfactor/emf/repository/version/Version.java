package com.humanfactor.emf.repository.version;

import com.humanfactor.emf.repository.change.ChangePackage;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * An immutable stored state of a project — a node in the version tree (spec §4.3).
 *
 * <p>Holds the {@link ChangePackage} that transformed its predecessor into it, and may
 * hold a full-state {@link Snapshot}. Tree links ({@code previous}, {@code next},
 * {@code mergedFrom}) are stored as {@link VersionId}s and resolved through the
 * persistence provider.
 */
public final class Version implements Serializable {

    private static final long serialVersionUID = 1L;

    private final VersionId id;
    private final String branch;
    private final int sequence;
    private final VersionId previous;      // null for the root version
    private final VersionId mergedFrom;    // null unless this version is a cross-branch merge
    private final ChangePackage changePackage;
    private final Snapshot snapshot;       // null unless a snapshot is materialized here
    private final String historyChain;     // option D; null for a version written before chains existed
    private final List<VersionId> next = new ArrayList<>();

    public Version(VersionId id, String branch, int sequence, VersionId previous,
                   VersionId mergedFrom, ChangePackage changePackage, Snapshot snapshot) {
        this(id, branch, sequence, previous, mergedFrom, changePackage, snapshot, null);
    }

    /**
     * The full form, carrying the option D history chain.
     *
     * <p>The seven-argument form delegates here with a null chain, which is what a version decoded from a blob
     * written before chains existed genuinely has. Kept rather than migrated away because the distinction is the
     * point: a version with no chain cannot be compared, and inventing one at construction would make an
     * unverifiable version indistinguishable from a verified one.
     */
    public Version(VersionId id, String branch, int sequence, VersionId previous, VersionId mergedFrom,
                   ChangePackage changePackage, Snapshot snapshot, String historyChain) {
        this.id = id;
        this.branch = branch;
        this.sequence = sequence;
        this.previous = previous;
        this.mergedFrom = mergedFrom;
        this.changePackage = changePackage;
        this.snapshot = snapshot;
        this.historyChain = historyChain;
    }

    public VersionId id() {
        return id;
    }

    public String branch() {
        return branch;
    }

    public int sequence() {
        return sequence;
    }

    public VersionId previous() {
        return previous;
    }

    public VersionId mergedFrom() {
        return mergedFrom;
    }

    public ChangePackage changePackage() {
        return changePackage;
    }

    public Snapshot snapshot() {
        return snapshot;
    }

    public boolean hasSnapshot() {
        return snapshot != null;
    }

    /**
     * The digest of this version's state, or {@code null} when there is nothing to report it from.
     *
     * <p><b>Null means two different things and neither is drift.</b> A version with no snapshot never had a
     * digest computed — that is option B's deliberate sparseness, and the price of keeping the commit path free.
     * A version whose snapshot was read from a blob written before digests existed has one but did not store it.
     * Either way the answer to "what is this version's state digest?" is *ask the server to compute one*, which
     * is what {@code stateDigest} on the endpoint is for; what it must never be is "assume it matches".
     */
    public String stateDigest() {
        return snapshot == null ? null : snapshot.stateDigest();
    }

    /**
     * This version's running hash over the operation history (option D), or null where none was recorded.
     *
     * <p><b>Unlike {@link #stateDigest()} this is not snapshot-scoped.</b> A state digest exists only where a
     * snapshot landed, because computing one costs a full materialisation; folding a chain costs the change
     * package this version already holds, so every version written since chains existed carries one. That
     * difference in cost is the whole reason option D sits on the commit path and option A does not.
     *
     * <p>Null means the version predates chains — not that its history is suspect. A chain comparison that
     * reaches a null stops rather than reporting a mismatch, for the same reason a state digest of null is not
     * drift: <em>a check that could not run must not look like a check that failed</em>, in either direction.
     */
    public String historyChain() {
        return historyChain;
    }

    public List<VersionId> next() {
        return next;
    }

    /** Registers a child version id (maintained by the versioning engine on append). */
    public void addNext(VersionId child) {
        next.add(child);
    }

    @Override
    public String toString() {
        return "Version(" + id + ", branch=" + branch + ", seq=" + sequence
                + (snapshot != null ? ", snapshot" : "") + ")";
    }
}
