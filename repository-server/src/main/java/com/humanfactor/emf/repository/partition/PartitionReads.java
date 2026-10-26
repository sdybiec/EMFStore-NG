package com.humanfactor.emf.repository.partition;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.api.PartitionRead;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.server.codec.BlobBackedProject;
import com.humanfactor.emf.repository.server.codec.SnapshotIndex;
import com.humanfactor.emf.repository.version.Snapshot;

import java.util.Optional;

/**
 * The one implementation of a partition-scoped read, so that every provider implementing
 * {@link PartitionScopedReads} shares it rather than restating it.
 *
 * <h2>What makes this "without the walk"</h2>
 *
 * Three steps, none of which touches an element outside the partition:
 *
 * <ol>
 *   <li>{@code SnapshotIndex.partitioningUnder} — the membership, gated on the declaration. One array lookup per
 *       element <em>in the partition</em>, and the index itself was built when the blob was indexed.</li>
 *   <li>{@code Partitioning.membersOf} — the partition's slots, answered from the derived partition-ordered view
 *       by binary search over the runs, so the cost is the partition's size and not the project's.</li>
 *   <li>{@code elementForReading} per member — each decodes exactly one element out of the blob.</li>
 * </ol>
 *
 * <p><b>{@code elementForReading} and not {@code element}</b>, which is the difference between a scoped read and
 * a scoped read that materialises the project anyway: {@code element} promotes into the blob-backed project's
 * overlay, so reading k members that way would leave k elements resident in a project the caller is about to
 * discard. Reading decodes and hands back, and the base stays unmaterialised — asserted in the tests through
 * {@code residentElements()} rather than argued here.
 *
 * <p>The decoded elements go into a fresh {@link InMemoryProject}, which is what makes the result independent of
 * the blob: the caller holds k elements, not a window onto a megabyte of bytes it cannot release.
 */
public final class PartitionReads {

    private PartitionReads() {
    }

    /**
     * Reads one partition out of {@code snapshot}, or empty when it cannot be served from an index.
     *
     * <p>Empty covers: a snapshot whose state is not blob-backed (nothing to index), a blob with no partitioning
     * or one computed under another declaration (the gate refuses), and a {@code member} the snapshot does not
     * hold. See {@link PartitionScopedReads} for why these are one answer and not five.
     *
     * @param member any element of the wanted partition — its root or any other member. The returned
     *               {@link PartitionRead#root()} is the partition's real root, which is not necessarily what was
     *               asked for
     *
     * @param declarationFingerprint the project's <b>current</b> declaration, from
     *                               {@code CurrentPartitioning.fingerprintOf}; never spelled by a caller
     */
    public static Optional<PartitionRead> of(Snapshot snapshot, String declarationFingerprint,
                                             ModelElementId member) {
        if (snapshot == null || declarationFingerprint == null || member == null) {
            return Optional.empty();
        }
        // stateOwned(), not state(): state() deep-copies the whole project, which is the materialisation this
        // read exists to avoid and would make every scoped read cost more than a whole-project one.
        if (!(snapshot.stateOwned() instanceof BlobBackedProject lazy)) {
            return Optional.empty();
        }
        SnapshotIndex index = lazy.base();
        Optional<SnapshotIndex.Partitioning> gated = index.partitioningUnder(declarationFingerprint);
        if (gated.isEmpty()) {
            return Optional.empty();
        }
        SnapshotIndex.Partitioning partitioning = gated.get();

        // ANY member addresses its partition, not only the root. Step 4 resolves an inter-partition reference
        // "by fetching the partition that holds the target", and a proxy holds a target id without knowing
        // whether it is a root -- so requiring the root would make the step-4 caller look one up first, from an
        // index it does not have. The read reports the TRUE root below, which is the part that has to be right:
        // echoing the caller's id would have this claim a track was its own partition's root.
        int rootSlot = partitioning.rootOf(member);
        if (rootSlot == SnapshotIndex.ABSENT) {
            return Optional.empty();
        }
        ModelElementId root = index.idAt(rootSlot);
        int[] members = partitioning.membersOf(rootSlot);
        if (members.length == 0) {
            return Optional.empty();
        }

        InMemoryProject scoped = new InMemoryProject();
        for (int slot : members) {
            ModelElement element = lazy.elementForReading(index.idAt(slot));
            if (element == null) {
                // The index named a slot the project cannot read. Refusing beats returning a partition short of
                // a member, which is indistinguishable from a smaller partition.
                return Optional.empty();
            }
            scoped.addElement(element);
        }
        return Optional.of(new PartitionRead(root, declarationFingerprint, scoped, index.size()));
    }
}
