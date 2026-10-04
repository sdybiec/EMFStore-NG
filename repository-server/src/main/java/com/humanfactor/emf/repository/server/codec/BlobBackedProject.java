package com.humanfactor.emf.repository.server.codec;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.persistence.PersistenceException;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;

/**
 * A {@link Project} answered from a stored snapshot's bytes plus an overlay of what has changed since
 * (ADR 0017 §4) — the implementation whose whole point is that a project does not have to be resident.
 *
 * <pre>{@code
 * base blob + span index      immutable, shared by every copy
 *   + overlay                 the elements created, or handed out for mutation, since the base
 *   + tombstones              the ids removed since the base
 * }</pre>
 *
 * <h2>Why this and not a prefetch set</h2>
 *
 * This needs <b>no claim about what an operation touches</b>, which is the whole argument of ADR 0017 §3: the
 * project answers every query an operation can ask, whatever it asks, so there is no set to get wrong. An element
 * an operation reaches for is decoded on demand; one it never mentions is never resident.
 *
 * <h2>{@code element} promotes, and that is not an optimisation</h2>
 *
 * {@code apply} mutates the element it is handed, in place. So an element decoded from the base and handed back
 * without being recorded would take the mutation into a detached copy and lose it. {@link #element} therefore
 * <b>promotes into the overlay</b>, and the cost is that a whole-project walk through {@code element} would
 * promote the whole project — which is what {@link #elementForReading} exists to avoid, and why its contract says
 * the caller must not retain or mutate what it is handed.
 *
 * <h2>What it does not do</h2>
 *
 * Not thread-safe, exactly like {@link com.humanfactor.emf.repository.model.InMemoryProject}: the versioning
 * engine holds a per-project lock around everything that touches a state. And it <b>retains its blob</b> — that
 * is what it is — so a caller decoding many versions in a loop now holds each one's bytes rather than each one's
 * graph. For the snapshot cache that is a four-fold improvement; for anything that assumed a decoded array was
 * free to drop, it is a change, and {@code Snapshot}'s javadoc says so.
 */
public final class BlobBackedProject implements Project, ByteBackedProject {

    private final SnapshotIndex base;
    private final Map<ModelElementId, ModelElement> overlay = new LinkedHashMap<>();
    private final Set<ModelElementId> tombstones = new HashSet<>();
    private long structuralVersion;

    public BlobBackedProject(SnapshotIndex base) {
        if (!base.hasSnapshot()) {
            throw new IllegalArgumentException(
                    "the version this index describes stores no snapshot, so there is no base state to read; "
                            + "an empty project here would answer \"empty\" for a library");
        }
        this.base = base;
    }

    private BlobBackedProject(BlobBackedProject from) {
        // The base and its index are shared by reference: a stored blob is written once and never edited, so
        // this is not aliasing live state (ADR 0017 §5.3). The overlay is what gets copied.
        this.base = from.base;
        this.tombstones.addAll(from.tombstones);
        for (Map.Entry<ModelElementId, ModelElement> each : from.overlay.entrySet()) {
            this.overlay.put(each.getKey(), each.getValue().deepCopy());
        }
        this.structuralVersion = from.structuralVersion;
    }

    @Override
    public boolean contains(ModelElementId id) {
        if (overlay.containsKey(id)) {
            return true;
        }
        return !tombstones.contains(id) && base.contains(id);
    }

    @Override
    public ModelElement element(ModelElementId id) {
        ModelElement promoted = overlay.get(id);
        if (promoted != null) {
            return promoted;
        }
        if (tombstones.contains(id)) {
            return null;
        }
        int offset = base.offsetOf(id);
        if (offset == SnapshotIndex.ABSENT) {
            return null;
        }
        ModelElement decoded = decode(offset, base.lengthOf(id));
        overlay.put(id, decoded); // see the class note: a handed-out element must be the one that is kept
        return decoded;
    }

    @Override
    public void addElement(ModelElement element) {
        ModelElementId id = element.id();
        boolean wasPresent = contains(id);
        tombstones.remove(id);
        overlay.put(id, element);
        if (!wasPresent) {
            structuralVersion++;
        }
    }

    @Override
    public void removeElement(ModelElementId id) {
        if (!contains(id)) {
            return;
        }
        overlay.remove(id);
        tombstones.add(id);
        structuralVersion++;
    }

    /**
     * The current element ids, read one at a time rather than built into a list.
     *
     * <p>{@code Project} documents this as "a snapshot of the current element ids (safe to iterate while
     * mutating)", and a lazy iterable satisfies that for a reason rather than by luck: the base is immutable, and
     * the overlay's keys and the tombstones are copied at the moment of the call. What it does not do is hold half
     * a million ids to say so.
     *
     * <p>An element promoted out of the base appears once, in the overlay pass, not twice.
     */
    @Override
    public Iterable<ModelElementId> elementIds() {
        Set<ModelElementId> live = new HashSet<>(overlay.keySet());
        Set<ModelElementId> gone = new HashSet<>(tombstones);
        List<ModelElementId> fromOverlay = new ArrayList<>(overlay.keySet());
        return () -> new Iterator<>() {

            private int slot;
            private int overlayAt;
            private ModelElementId next = advance();

            private ModelElementId advance() {
                while (slot < base.size()) {
                    ModelElementId candidate = base.idAt(slot++);
                    if (!gone.contains(candidate) && !live.contains(candidate)) {
                        return candidate;
                    }
                }
                return overlayAt < fromOverlay.size() ? fromOverlay.get(overlayAt++) : null;
            }

            @Override
            public boolean hasNext() {
                return next != null;
            }

            @Override
            public ModelElementId next() {
                if (next == null) {
                    throw new NoSuchElementException();
                }
                ModelElementId current = next;
                next = advance();
                return current;
            }
        };
    }

    /**
     * Reads an element without promoting it — the read-only access of ADR 0017 §4.4.
     *
     * <p>This is the method the design turns on. {@link #element} has to promote, so a digest that walked the
     * project through it would make the whole project resident and undo the point. Here a base element is
     * decoded, handed over, and not kept; an element already in the overlay is handed over as it is, because the
     * overlay <em>is</em> the current value and copying it would hide an edit from the digest.
     */
    @Override
    public ModelElement elementForReading(ModelElementId id) {
        ModelElement promoted = overlay.get(id);
        if (promoted != null) {
            return promoted;
        }
        if (tombstones.contains(id)) {
            return null;
        }
        int offset = base.offsetOf(id);
        return offset == SnapshotIndex.ABSENT ? null : decode(offset, base.lengthOf(id));
    }

    @Override
    public long structuralVersion() {
        return structuralVersion;
    }

    @Override
    public Project copy() {
        return new BlobBackedProject(this);
    }

    /** How many elements are resident — the overlay, which is what ADR 0017's budget calls the overlay. */
    public int residentElements() {
        return overlay.size();
    }

    /** The index this project reads through, for the encode that copies unchanged elements forward. */
    public SnapshotIndex base() {
        return base;
    }

    @Override
    public byte[] bytes() {
        return base.blob();
    }

    /**
     * {@inheritDoc}
     *
     * <p>An element in the overlay is <b>not</b> unchanged, even if nothing has actually been written to it: it
     * has been handed out, and this cannot know whether the caller mutated it. That direction of error costs a
     * re-encode of an element that did not need one; the other direction would store last version's bytes for an
     * element that was edited, and would do it silently.
     */
    @Override
    public boolean unchangedFromBase(ModelElementId id) {
        return !overlay.containsKey(id) && !tombstones.contains(id) && base.contains(id);
    }

    @Override
    public int baseOffsetOf(ModelElementId id) {
        return base.offsetOf(id);
    }

    @Override
    public int baseLengthOf(ModelElementId id) {
        return base.lengthOf(id);
    }

    private ModelElement decode(int offset, int length) {
        try (DataInputStream in =
                new DataInputStream(new ByteArrayInputStream(base.blob(), offset, length))) {
            return BinaryVersionCodec.readElementAt(in);
        } catch (IOException e) {
            throw new PersistenceException("read element at " + offset + " (" + length + " bytes)", e);
        }
    }
}
