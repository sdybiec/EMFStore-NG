package com.humanfactor.emf.repository.partition;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.Objects;

/**
 * One partition's members, read without decoding the rest of the snapshot — step 2 of
 * {@code docs/design/partition-scoped-reads.md}.
 *
 * <h2>This is deliberately not a {@link Project}</h2>
 *
 * It holds one, and the distinction is the most important thing about this type. <b>A partition's members are
 * not a project; they are a fragment of one.</b> Every reference that crosses out of the partition points at an
 * element this does not contain, which is what step 4's EMF proxies exist to resolve.
 *
 * <p>The failure that makes this worth a type rather than a comment: <b>a fragment used as a commit base deletes
 * the rest of the project.</b> A commit is computed against the state the client holds, so a client holding one
 * partition and committing against it states that every element outside that partition is gone. The result would
 * be a well-formed commit, a valid blob and a silently destroyed project — the most expensive failure available
 * anywhere in this design.
 *
 * <p>So the members never leave here as a bare {@code Project}. A caller that wants to pass this somewhere has to
 * reach through {@link #members()} and name what it is doing, and no signature in this repository accepts a
 * {@code PartitionRead} where a project is expected. That does not make the mistake impossible; it makes it
 * visible at the call site, which is the same bargain {@code CurrentPartitioning}'s scope and
 * {@code SnapshotIndex.partitioningUnder}'s gate strike on the other two hazards in this design.
 *
 * @param root                   the id naming this partition — the partition root, not an ordinal
 * @param declarationFingerprint the containment/fragmenting declaration this membership was computed under, and
 *                               under which it was just verified; carried so a caller can log or compare it
 * @param members                the partition's elements, and nothing else
 * @param snapshotElementCount   how many elements the whole snapshot holds, so a caller can see the size of what
 *                               it did <em>not</em> read. The saving is this minus {@link #size()}; keeping both
 *                               here is what lets a measurement assert the read was scoped rather than assume it
 */
public record PartitionRead(ModelElementId root, String declarationFingerprint, Project members,
                            int snapshotElementCount) {

    public PartitionRead {
        Objects.requireNonNull(root, "root");
        Objects.requireNonNull(declarationFingerprint, "declarationFingerprint");
        Objects.requireNonNull(members, "members");
        if (snapshotElementCount < 0) {
            throw new IllegalArgumentException("snapshotElementCount: " + snapshotElementCount);
        }
    }

    /** How many elements this partition holds. */
    public int size() {
        int size = 0;
        for (ModelElementId ignored : members.elementIds()) {
            size++;
        }
        return size;
    }

    /**
     * The fraction of the snapshot this read did not decode — the thing the whole feature is for, available
     * from the read itself rather than from a separate measurement.
     */
    public double fractionNotRead() {
        return snapshotElementCount == 0 ? 0.0 : 1.0 - (double) size() / snapshotElementCount;
    }
}
