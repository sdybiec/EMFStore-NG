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
 * <p>So this holds <b>three parallel {@code int} arrays and no objects at all</b>: the id's hash, the element's
 * offset, and its length, sorted by hash. A lookup binary-searches the hash, then <b>verifies the id by reading
 * it back out of the blob</b> at the candidate offset — which is sound because an element's first field is its id
 * and a stored blob is immutable. Equal hashes are a run, scanned in order, so collisions are correctness-neutral
 * rather than merely unlikely. Three {@code int[500_000]} is <b>6&nbsp;MB</b>, and §6's row is corrected
 * downwards.
 *
 * <p>The sort is by hash and <em>not</em> by id, which is worth stating because {@code ProjectDigest} needs
 * canonical (id) order and cannot get it from here. That is deliberate: a hash order costs nothing to build and
 * is all a lookup needs, and the digest walks the blob in <em>blob</em> order and sorts separately. An index
 * sorted by id string would have to hold the strings to sort them, which is the 56 MB again.
 */
public final class SnapshotIndex {

    /** What {@link #offsetOf} and {@link #lengthOf} answer for an id this index does not hold. */
    public static final int ABSENT = -1;

    private final int[] hashes;
    private final int[] offsets;
    private final int[] lengths;
    private final boolean hasSnapshot;
    private final byte[] blob;

    SnapshotIndex(byte[] blob, int[] hashes, int[] offsets, int[] lengths, boolean hasSnapshot) {
        this.blob = blob;
        this.hashes = hashes;
        this.offsets = offsets;
        this.lengths = lengths;
        this.hasSnapshot = hasSnapshot;
    }

    /** How many elements the snapshot holds. */
    public int size() {
        return hashes.length;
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
        return 3L * 4 * hashes.length; // three int arrays; the ids are not held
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
        int found = Arrays.binarySearch(hashes, hash);
        if (found < 0) {
            return -1;
        }
        int first = found;
        while (first > 0 && hashes[first - 1] == hash) {
            first--;
        }
        for (int slot = first; slot < hashes.length && hashes[slot] == hash; slot++) {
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
        if (blob[at] != 1) {
            throw new IllegalStateException(
                    "element at " + at + " does not begin with a present id; the index does not describe this blob");
        }
        int length = ((blob[at + 1] & 0xFF) << 8) | (blob[at + 2] & 0xFF);
        return ModifiedUtf8.decode(blob, at + 3, length);
    }
}
