package com.humanfactor.emf.repository.partition;

import com.humanfactor.emf.repository.api.PartitionRead;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.Optional;

/**
 * A provider that can answer one partition without reading the rest of the snapshot — step 2 of
 * {@code docs/design/partition-scoped-reads.md}.
 *
 * <h2>A probe, for the reason {@code LazySnapshotReads} is one</h2>
 *
 * The design note says "{@code PersistenceProvider} and {@code VersioningEngine} gain a read". It is a probe
 * interface instead, because this repository already decided that question for the identical case: lazy snapshot
 * reads are a capability some providers and some blobs cannot serve, and {@code LazySnapshotReads} records why
 * that makes it "a probe and not a method on {@code PersistenceProvider}". Every word of its reasoning applies
 * here and more sharply — a partition-scoped read additionally needs a <em>declaration</em>, a FORMAT_5 blob
 * carrying a partitioning, and that partitioning to be current. An in-memory provider holding decoded versions
 * can satisfy none of it.
 *
 * <p>The failure being avoided is the same too: a provider that answered this when it could not serve it would
 * hand back a fragment that is <b>missing elements rather than visibly absent</b>, and a fragment short of
 * members is indistinguishable from a small partition. So the contract is to return empty rather than to guess.
 *
 * <h2>Empty is the ordinary answer, and the caller walks</h2>
 *
 * Empty is returned for every reason a scoped read cannot be served, and they are not distinguished here:
 * the project declared no cut, the version carries no snapshot, the blob predates FORMAT_5, its partitioning was
 * computed under a declaration that has since moved, or no element names {@code root} as its partition root.
 * A caller's response to all of them is the same — read the whole project, which is always correct and merely
 * slower — and a caller that wants to know <em>which</em> has {@code SnapshotIndex.partitioningIsStaleUnder} for
 * the one case worth acting on.
 *
 * <p><b>This interface never falls back.</b> It answers from the index or not at all, because a read that
 * quietly walked the project would make the whole feature unobservable: it would always succeed, and nothing
 * would say whether it had been fast.
 */
public interface PartitionScopedReads {

    /**
     * The members of the partition holding {@code member} in {@code projectId} at {@code version}, or empty when
     * this provider cannot serve a scoped read of it.
     *
     * <p><b>Addressed by any member, not only by the root.</b> Step 4 resolves an inter-partition reference "by
     * fetching the partition that holds the target", and a proxy holds a target id without knowing whether it is
     * a root — so requiring one would make that caller look it up first, from an index it does not have. The
     * returned {@link PartitionRead#root()} is the partition's real root, which is often not what was asked for.
     *
     * @param member any element of the wanted partition
     */
    Optional<PartitionRead> readPartition(String projectId, VersionId version, ModelElementId member);
}
