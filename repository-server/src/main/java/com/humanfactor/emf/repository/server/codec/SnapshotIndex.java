package com.humanfactor.emf.repository.server.codec;

import com.humanfactor.emf.repository.model.ModelElementId;

import java.util.Arrays;

/**
 * Where every element of a stored snapshot lies inside its blob — the structure that lets a project be answered
 * from bytes instead of from a materialised object graph (ADR 0017 §5.1).
 *
 * <h2>It holds no ids, and that is the whole design</h2>
 *
 * The obvious index is a {@code Map<ModelElementId, long[]>}, and ADR 0017 §6 priced one at "roughly 500,000
 * entries of an id string, a long and an int" — about 21&nbsp;MB. <b>That arithmetic was wrong, and wrong in the
 * expensive direction</b>: it counted the fields and not the objects. A real such map holds, per entry, a
 * {@code HashMap.Node}, a {@code ModelElementId}, the {@code String} inside it and that string's byte array — on
 * a 36-character UUID, something like 110 bytes rather than 40. Half a million of those is <b>~56&nbsp;MB</b>, and
 * the ids are the bulk of it.
 *
 * <p>So this holds <b>four parallel {@code int} arrays and no objects at all</b>. {@code offsets} and
 * {@code lengths} are in <b>blob order</b>, indexed by slot; {@code sortedHashes} and {@code sortedSlots} are the
 * lookup, ascending by id hash. A lookup binary-searches the hash, then <b>verifies the id by reading it back out
 * of the blob</b> at the candidate offset — which is sound because an element's first field is its id and a stored
 * blob is immutable. Equal hashes are a run, scanned in order, so collisions are correctness-neutral rather than
 * merely unlikely. Four {@code int[500_000]} is <b>8&nbsp;MB</b> against §6's projected 21.
 *
 * <h2>Blob order is load-bearing, and the first version of this got it wrong</h2>
 *
 * The offsets were originally stored in hash order, because that was the order the sort produced and nothing
 * seemed to care. It cost an afternoon: a lazy project enumerates its ids by walking these slots, so a
 * hash-ordered index made a copy-forward encode write the elements in hash order — and an untouched project then
 * re-encoded to a blob that was <em>equivalent</em> to its base and not <em>equal</em> to it, which is the one
 * guard the copy-forward path has. Blob order restores it: copying every element forward reproduces the base
 * blob byte for byte.
 *
 * <p>The sort is by hash and not by id, which is worth stating because {@code ProjectDigest} needs canonical (id)
 * order and cannot get it from here. That is deliberate: a hash order costs nothing to build and is all a lookup
 * needs, and the digest sorts the ids itself. An index sorted by id string would have to hold the strings to sort
 * them, which is the 56 MB again.
 */
public final class SnapshotIndex {

    /** What {@link #offsetOf} and {@link #lengthOf} answer for an id this index does not hold. */
    public static final int ABSENT = -1;

    private final int[] offsets;      // blob order
    private final int[] lengths;      // blob order
    private final int[] sortedHashes; // ascending
    private final int[] sortedSlots;  // parallel to sortedHashes, into offsets/lengths
    private final boolean hasSnapshot;
    private final byte[] blob;

    /**
     * Blob order, parallel to {@link #offsets}: the <b>slot of the partition root</b> the element at this slot
     * belongs to, or {@code null} when this blob records no partitioning (every format before FORMAT_5, and a
     * FORMAT_5 snapshot encoded with no declaration).
     *
     * <p>Design: {@code docs/design/addressable-partition-membership.md}. The root's slot rather than a dense
     * ordinal, so the array is self-describing — {@link #idAt}{@code (partitionRoot[slot])} is the partition's
     * root id, and no side table exists to keep in step or migrate. Two elements are co-resident exactly when
     * their entries are equal, which is the only predicate a partition-scoped read needs.
     */
    private final int[] partitionRoot;

    /**
     * A fingerprint of the containment/fragmenting declaration {@link #partitionRoot} was computed under, or
     * {@code null} with it.
     *
     * <p>Carried rather than trusted: partitions mean nothing except under the declaration that produced them,
     * so a caller that holds the project's current declaration compares it to this and treats a mismatch as
     * "no partitioning recorded". This class cannot make that comparison — it has no idea what the project's
     * current declaration is — which is why it exposes the fingerprint instead of checking it.
     */
    private final String partitioningFingerprint;

    /**
     * The partition-ordered view of {@link #partitionRoot}, derived on first use and never stored.
     *
     * <p><b>Derived rather than encoded, which is the one correction the consumer's measurement forced.</b> The
     * design argued one array was enough because collecting a partition is a scan of {@code n} ints against the
     * cost of decoding the elements it finds — three orders of magnitude apart. On the consumer's real skew
     * that gap closes: a partition of ~57 elements out of 627,941 means the scan (2.5 MB) is comparable to the
     * decode it saves, so the scan would become the cost of the feature. It is derived in memory rather than
     * added to the format, so it costs a format nothing and can be built or dropped without a migration.
     */
    private volatile int[] byPartition; // slots, grouped by partition root; parallel to partitionStart's runs
    private volatile int[] partitionStart; // ascending run starts into byPartition, terminated by its length

    SnapshotIndex(byte[] blob, int[] offsets, int[] lengths, int[] sortedHashes, int[] sortedSlots,
            boolean hasSnapshot) {
        this(blob, offsets, lengths, sortedHashes, sortedSlots, hasSnapshot, null, null);
    }

    SnapshotIndex(byte[] blob, int[] offsets, int[] lengths, int[] sortedHashes, int[] sortedSlots,
            boolean hasSnapshot, int[] partitionRoot, String partitioningFingerprint) {
        this.blob = blob;
        this.offsets = offsets;
        this.lengths = lengths;
        this.sortedHashes = sortedHashes;
        this.sortedSlots = sortedSlots;
        this.hasSnapshot = hasSnapshot;
        if (partitionRoot != null && partitionRoot.length != offsets.length) {
            throw new IllegalArgumentException("a partition entry per element or none: " + partitionRoot.length
                    + " entries for " + offsets.length + " elements");
        }
        this.partitionRoot = partitionRoot;
        this.partitioningFingerprint = partitionRoot == null ? null : partitioningFingerprint;
    }

    /** How many elements the snapshot holds. */
    public int size() {
        return offsets.length;
    }

    /** The blob this index describes, which the index does not copy and must not be allowed to change. */
    public byte[] blob() {
        return blob;
    }

    /**
     * Whether the version this describes carried a snapshot at all.
     *
     * <p>Without it, {@code size() == 0} is two different facts — a snapshot of an empty project, and a version
     * that stores no snapshot — and a lazy project built on the second would answer "empty" for a library.
     */
    public boolean hasSnapshot() {
        return hasSnapshot;
    }

    /**
     * The total length of every element's bytes — what a copy-forward encode re-spends unchanged, and the base
     * term in an {@code O(changed)} {@code sizeOf}.
     *
     * <p>A sum rather than {@code lastEnd - firstStart}: the two are equal because the elements are contiguous,
     * and the sum is the one that stays right if that ever stops being true.
     */
    public long bodyLength() {
        long total = 0;
        for (int length : lengths) {
            total += length;
        }
        return total;
    }

    public boolean contains(ModelElementId id) {
        return slotOf(id) >= 0;
    }

    /** Where {@code id}'s element starts in {@link #blob}, or {@link #ABSENT}. */
    public int offsetOf(ModelElementId id) {
        int slot = slotOf(id);
        return slot < 0 ? ABSENT : offsets[slot];
    }

    /** How many bytes {@code id}'s element occupies, or {@link #ABSENT}. */
    public int lengthOf(ModelElementId id) {
        int slot = slotOf(id);
        return slot < 0 ? ABSENT : lengths[slot];
    }

    /**
     * The id of the element at {@code slot}, read out of the blob rather than held.
     *
     * <p>The cost of holding no ids: a walk over every id pays a short read per element instead of a field
     * access. That is the right trade — a lookup never needs it, and the two walks that do (the digest and the
     * generic encode) go one element at a time anyway, so the ids are transient there too. The alternative was
     * ~56 MB of resident ids to save this.
     */
    public ModelElementId idAt(int slot) {
        return ModelElementId.fromString(idStringAt(slot));
    }

    /** The element at a slot, in blob order — for the walks that want every element and no lookups. */
    public int offsetAt(int slot) {
        return offsets[slot];
    }

    public int lengthAt(int slot) {
        return lengths[slot];
    }

    /**
     * What this index costs in bytes of its own, which is the number ADR 0017 §6 reports — four {@code int}
     * arrays, five when the blob records a partitioning, and the ids are never held.
     *
     * <p>The derived partition-ordered view is <b>not</b> counted, and that is a reporting decision rather than
     * an oversight: it is built on demand and can be dropped, so a figure that included it would depend on
     * whether anyone had asked a question yet. {@link #partitionViewFootprint()} reports it separately.
     */
    public long footprint() {
        return 4L * (partitionRoot == null ? 4 : 5) * offsets.length;
    }

    /** What the derived partition-ordered view costs once built, or 0 before anything has asked for it. */
    public long partitionViewFootprint() {
        int[] view = byPartition;
        int[] starts = partitionStart;
        return view == null ? 0 : 4L * view.length + 4L * (starts == null ? 0 : starts.length);
    }

    /** Whether this blob recorded a partitioning at all (FORMAT_5 with a declaration; nothing older). */
    public boolean hasPartitions() {
        return partitionRoot != null;
    }

    /**
     * The declaration this blob's partitioning was computed under, or empty when it records none.
     *
     * <p><b>Diagnostic only.</b> It is here so an operator can see which declaration a snapshot was partitioned
     * under; it is not the way to decide whether that partitioning is usable. That is
     * {@link #partitioningUnder(String)}, which does the comparison itself rather than handing out a string and
     * trusting the caller to make it.
     */
    public java.util.Optional<String> partitioningFingerprint() {
        return java.util.Optional.ofNullable(partitioningFingerprint);
    }

    /**
     * This snapshot's partition membership, <b>but only if it was computed under {@code declarationFingerprint}</b>
     * — empty otherwise, which covers a blob that records no partitioning and one that records a stale.
     *
     * <h2>Why membership is behind this and not beside it</h2>
     *
     * Until this existed the accessors answered unconditionally and the fingerprint sat next to them with a
     * javadoc asking the caller to compare it: <i>"a caller holding the project's current declaration compares
     * the two and treats a mismatch as no partitioning."</i> That is a correctness rule written where a reader of
     * the <em>call site</em> cannot see it, and the failure if it is forgotten is silent — a stale assignment
     * puts an element in another partition's answer, and a partition-scoped read built on it returns a confidently
     * wrong subset of the project. No later check would catch it: the blob is internally consistent, every id
     * resolves, and only the declaration it was computed under has moved.
     *
     * <p>So the comparison is the only door. The returned {@link Partitioning}'s existence is the proof that the
     * declaration agreed, which is the same shape as {@link CurrentPartitioning}'s scope on the write side: the
     * guard is <em>where</em> you can get the answer, not a condition someone has to remember to evaluate.
     *
     * <p>A mismatch is not an error and does not throw. The right response is to answer the read from the whole
     * project, which is always correct and merely slower — but see {@link #partitioningIsStaleUnder(String)} for
     * telling a stale assignment from an absent one, because falling back silently hides a project whose
     * snapshots are owed a re-partition.
     *
     * @param declarationFingerprint the project's <em>current</em> declaration, from
     *                               {@link CurrentPartitioning#fingerprintOf} and never spelled by the caller
     */
    public java.util.Optional<Partitioning> partitioningUnder(String declarationFingerprint) {
        java.util.Objects.requireNonNull(declarationFingerprint, "declarationFingerprint");
        if (partitionRoot == null || !declarationFingerprint.equals(partitioningFingerprint)) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(new Partitioning());
    }

    /**
     * Whether this blob records a partitioning computed under <b>some other</b> declaration than
     * {@code declarationFingerprint}.
     *
     * <p>The difference between this and an empty {@link #partitioningUnder} is the difference between "this
     * project never declared a cut" and "this project's declaration changed and its snapshots still carry the old
     * one" — the second is a condition worth logging and eventually re-partitioning for, and both reach a reader
     * as the same empty optional. Distinguishable rather than inferred, because the silent fallback is the thing
     * most likely to make a feature look like it is working when it has turned itself off.
     */
    public boolean partitioningIsStaleUnder(String declarationFingerprint) {
        java.util.Objects.requireNonNull(declarationFingerprint, "declarationFingerprint");
        return partitionRoot != null && !declarationFingerprint.equals(partitioningFingerprint);
    }

    /**
     * One snapshot's partition membership, reachable only through {@link #partitioningUnder(String)} and so only
     * under the declaration it was computed with.
     */
    public final class Partitioning {

        private Partitioning() {
        }

        /** The declaration this membership was computed under — the one the caller asked for. */
        public String fingerprint() {
            return partitioningFingerprint;
        }

        /**
         * The slot whose id names the partition holding {@code id}, or {@link #ABSENT} when this snapshot does
         * not hold {@code id}.
         */
        public int rootOf(ModelElementId id) {
            int slot = slotOf(id);
            return slot < 0 ? ABSENT : partitionRoot[slot];
        }

        /** The id naming the partition holding {@code id}, or empty when this snapshot does not hold it. */
        public java.util.Optional<ModelElementId> of(ModelElementId id) {
            int root = rootOf(id);
            return root == ABSENT ? java.util.Optional.empty() : java.util.Optional.of(idAt(root));
        }

        /**
         * Every element of the partition named by {@code rootSlot}, in blob order — the read this whole design is
         * for. Empty when no element names that slot as its root.
         *
         * <p>Answered from the derived partition-ordered view, so the cost is the partition's own size and not
         * the project's. The first call pays one sort of {@code n} slots; see {@link #byPartition}'s note for why
         * that view is derived here rather than encoded in the blob.
         */
        public int[] membersOf(int rootSlot) {
            if (rootSlot < 0 || rootSlot >= partitionRoot.length) {
                return new int[0];
            }
            int[] view = partitionView();
            int[] starts = partitionStart;
            // Binary-search the runs by their root, which is partitionRoot[view[start]] for each run.
            int lo = 0;
            int hi = starts.length - 2; // the last entry is the terminator
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                int root = partitionRoot[view[starts[mid]]];
                if (root == rootSlot) {
                    return java.util.Arrays.copyOfRange(view, starts[mid], starts[mid + 1]);
                }
                if (root < rootSlot) {
                    lo = mid + 1;
                } else {
                    hi = mid - 1;
                }
            }
            return new int[0];
        }

        /** How many distinct partitions this snapshot records. */
        public int count() {
            partitionView();
            return partitionStart.length - 1;
        }
    }

    private int[] partitionView() {
        int[] view = byPartition;
        if (view != null) {
            return view;
        }
        synchronized (this) {
            if (byPartition != null) {
                return byPartition;
            }
            int n = partitionRoot.length;
            // (root, slot) packed so one sort groups by partition and keeps blob order inside each group.
            long[] order = new long[n];
            for (int slot = 0; slot < n; slot++) {
                order[slot] = ((long) partitionRoot[slot] << 32) | (slot & 0xFFFFFFFFL);
            }
            java.util.Arrays.sort(order);
            int[] slots = new int[n];
            int[] starts = new int[n + 1];
            int runs = 0;
            for (int i = 0; i < n; i++) {
                slots[i] = (int) order[i];
                if (i == 0 || (order[i] >> 32) != (order[i - 1] >> 32)) {
                    starts[runs++] = i;
                }
            }
            starts[runs] = n; // the terminator, so a run's end is the next start
            partitionStart = java.util.Arrays.copyOf(starts, runs + 1);
            byPartition = slots;
            return slots;
        }
    }

    /**
     * The slot for {@code id}, or a negative value.
     *
     * <p>Binary-searches the hash, walks back to the start of its equal-hash run, then verifies each candidate
     * against the blob. The verification is not a belt-and-braces check: two ids with one hash is ordinary (a
     * two-character example is {@code "Aa"} and {@code "BB"}), and an index that trusted the hash would hand back
     * the wrong element's bytes, which decode cleanly.
     */
    private int slotOf(ModelElementId id) {
        int hash = id.hashCode();
        int found = Arrays.binarySearch(sortedHashes, hash);
        if (found < 0) {
            return -1;
        }
        int first = found;
        while (first > 0 && sortedHashes[first - 1] == hash) {
            first--;
        }
        for (int at = first; at < sortedHashes.length && sortedHashes[at] == hash; at++) {
            int slot = sortedSlots[at];
            if (idStringAt(slot).equals(id.value())) {
                return slot;
            }
        }
        return -1;
    }

    /**
     * The id string of the element at {@code slot}, read out of the blob.
     *
     * <p>An element's body starts with {@code writeStr} of its id: a boolean presence byte and then
     * {@code writeUTF}'s two-byte length followed by modified-UTF-8 bytes. An id is never null, so the presence
     * byte is always 1 — asserted rather than assumed, because a wrong guess here would silently compare the
     * wrong bytes.
     */
    private String idStringAt(int slot) {
        int at = offsets[slot];
        return ModifiedUtf8.decode(blob, at + 3, idLengthAt(blob, at));
    }

    /**
     * The {@code String} hash of the id an element at {@code at} begins with, without building the String
     * (ADR 0017 phase 9).
     *
     * <p>Here rather than in the collector that calls it, because it is the same byte arithmetic
     * {@link #idStringAt} uses to verify a lookup: if the two ever disagreed about where an id starts, every
     * lookup would miss and a lazy project would report an element it holds as absent. One copy, used by both.
     *
     * <p>{@code ModelElementId.hashCode()} is the id string's own {@code hashCode}, which is what makes this
     * possible at all — the index's sorted key is a {@code String} hash and nothing more.
     */
    static int idHashAt(byte[] blob, int at) {
        return ModifiedUtf8.hashOf(blob, at + 3, idLengthAt(blob, at));
    }

    /**
     * The byte length of the id at an element's start, checking the present-flag on the way past.
     *
     * <p>An id is never null, so the flag is always 1 — asserted rather than assumed, because a wrong guess
     * here would silently measure the wrong bytes.
     */
    private static int idLengthAt(byte[] blob, int at) {
        if (blob[at] != 1) {
            throw new IllegalStateException(
                    "element at " + at + " does not begin with a present id; the index does not describe this blob");
        }
        return ((blob[at + 1] & 0xFF) << 8) | (blob[at + 2] & 0xFF);
    }
}
