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

    SnapshotIndex(byte[] blob, int[] offsets, int[] lengths, int[] sortedHashes, int[] sortedSlots,
            boolean hasSnapshot) {
        this.blob = blob;
        this.offsets = offsets;
        this.lengths = lengths;
        this.sortedHashes = sortedHashes;
        this.sortedSlots = sortedSlots;
        this.hasSnapshot = hasSnapshot;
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

    /** What this index costs in bytes of its own, which is the number ADR 0017 §6 reports. */
    public long footprint() {
        return 4L * 4 * offsets.length; // four int arrays; the ids are not held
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
