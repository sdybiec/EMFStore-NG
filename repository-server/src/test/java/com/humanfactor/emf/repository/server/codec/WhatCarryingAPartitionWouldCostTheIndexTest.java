package com.humanfactor.emf.repository.server.codec;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>What it would cost to make an element's partition addressable</b> — the measurement
 * {@code docs/design/partition-scoped-reads.md} names as the thing missing before its step 1 can be designed.
 *
 * <h2>The question, as that note puts it</h2>
 *
 * Partition membership today "can only be <em>computed</em>, by walking", and step 1 is to make it known without
 * decoding the element. The note gives two candidate designs and says choosing between them "wants a measurement of
 * the index's size":
 *
 * <ul>
 *   <li><b>the snapshot index carries it</b> — a fifth parallel {@code int[]} in {@link SnapshotIndex}, beside the
 *       offset, length, hash and slot arrays it already holds;</li>
 *   <li><b>a catalog stored beside the snapshot</b> — a separate structure, which can be keyed by <em>slot</em>
 *       (an {@code int} per element, meaningless without the index it parallels) or by <em>id</em> (self-describing,
 *       readable without the index).</li>
 * </ul>
 *
 * <h2>What is measured</h2>
 *
 * <ul>
 *   <li><b>index</b> — {@link SnapshotIndex#footprint()}, which is exact: four {@code int} arrays and no objects.
 *       {@code SnapshotIndexTest} already pins it at 16 bytes an element; what is new here is reading it against
 *       the blob it rides on, so "+25%" can be judged against something.</li>
 *   <li><b>blob</b> — {@code codec.encode(..).length}, the bytes a snapshot row already stores.</li>
 *   <li><b>+ partition in the index</b> — a fifth {@code int[]}, computed as {@code 4 bytes × size}. Arithmetic
 *       rather than a built array, for the same reason {@code footprint()} is arithmetic: an {@code int[n]} has one
 *       size and measuring it would be measuring {@code Arrays}.</li>
 *   <li><b>a slot-keyed catalog, stored</b> — the same {@code int} per element, serialised into its own payload.</li>
 *   <li><b>an id-keyed catalog, stored</b> — every element's id as it appears in the blob, plus an {@code int}.
 *       Measured from the fixture's real ids rather than assumed, because the id is the whole difference.</li>
 * </ul>
 *
 * <p>Per-element figures are then scaled to the two real sizes the notes cite — 250,935 elements (the consumer's
 * measured library) and 503,497 (ADR 0017 §6's heap dump) — so the answer is in the units the decision is made in.
 *
 * <h2>What it cannot say</h2>
 *
 * Nothing about <em>heap</em> for the id-keyed shape. {@link SnapshotIndex}'s own note prices a
 * {@code Map<ModelElementId, …>} at about 110 bytes an entry against 40 counted as fields, and ~56 MB at half a
 * million elements; that arithmetic is cited, not re-measured, because a retained-heap sample is noisy and the
 * stored size below is not. And nothing about whether a partition-scoped read is worth building:
 * {@code WhatAPartitionScopedReadWouldSaveTest} is the other half of what the note asked for, and this one is only
 * about what the bookkeeping costs.
 */
class WhatCarryingAPartitionWouldCostTheIndexTest {

    private static final BinaryVersionCodec CODEC = new BinaryVersionCodec();

    /** The two sizes the surrounding notes actually cite, so a per-element figure lands in real units. */
    private static final int CONSUMER_LIBRARY = 250_935; // partition-scoped-reads.md
    private static final int HEAP_DUMP = 503_497;        // ADR 0017 §6

    /**
     * How an element's id is spelled. Not decoration: the id is the <em>only</em> thing separating the two
     * candidate designs, so measuring one id shape measures nothing. The first run of this test used {@code e0}
     * upward, found an id-keyed catalog only 2.2x a slot-keyed one, and was describing its own fixture — the
     * consumer's ids are UUID-shaped, which is the length {@link SnapshotIndex}'s own note prices at 36 bytes.
     */
    private enum Ids {
        SHORT("e0, e1, e2 ...") {
            @Override String of(int i) {
                return "e" + i;
            }
        },
        UUID("36-char UUID") {
            @Override String of(int i) {
                return new java.util.UUID(0x4000L | i, 0x8000_0000_0000_0000L | i).toString();
            }
        };

        private final String label;

        Ids(String label) {
            this.label = label;
        }

        abstract String of(int i);

        String label() {
            return label;
        }
    }

    private record Row(Ids ids, int elements, int blob, long bodyLength, long index, long idBytes) {

        double indexPerElement() {
            return (double) index / elements;
        }

        /** A fifth parallel int[]: the "index carries it" design, exactly. */
        long partitionArray() {
            return 4L * elements;
        }

        /** The same ints, serialised into a payload of their own: the slot-keyed catalog. */
        long slotKeyedCatalog() {
            return 4L * elements;
        }

        /** Every id as the blob spells it, plus an int: the id-keyed catalog, which is readable on its own. */
        long idKeyedCatalog() {
            return idBytes + 4L * elements;
        }

        double idKeyedPerElement() {
            return (double) idKeyedCatalog() / elements;
        }

        double idLength() {
            return (double) idBytes / elements;
        }
    }

    @Test
    void the_two_designs_differ_by_the_id_and_by_nothing_else() {
        List<Row> rows = new ArrayList<>();
        for (Ids ids : Ids.values()) {
            for (int elements : new int[] {5_000, 50_000}) {
                rows.add(measure(ids, elements));
            }
        }

        report(rows);

        for (Row row : rows) {
            // The index is its four arrays, exactly -- the floor every figure below is read against.
            assertEquals(16L * row.elements(), row.index(),
                    "SnapshotIndex is four int arrays; if this moved, every per-element figure printed above is "
                            + "describing a different structure");
            assertEquals(16.0, row.indexPerElement(), 0.0001);

            // Design 1 against design 2a: the SAME four bytes an element. The note expected the index's size to
            // decide between them; it does not, because neither stores anything the other does not.
            assertEquals(row.partitionArray(), row.slotKeyedCatalog(),
                    "a fifth int[] in the index and a slot-keyed catalog hold identical data; a size measurement "
                            + "cannot choose between them, and the choice is therefore about migration and about "
                            + "whether the catalog must be readable without the index");

            // And design 2b costs the ids, exactly the ids, and nothing else -- which is the arithmetic rather
            // than a magnitude, because the magnitude is a property of the id shape and not of the design.
            assertEquals(row.idBytes(), row.idKeyedCatalog() - row.slotKeyedCatalog(),
                    "an id-keyed catalog is a slot-keyed one plus the ids; if that stops being exactly true the "
                            + "comparison below is measuring something else");

            // Adding the fifth array is a quarter of the index -- and the index is a small part of the row.
            assertEquals(row.index() / 4, row.partitionArray(),
                    "the fifth array is exactly a quarter of a four-array index");
            assertTrue(row.index() + row.partitionArray() < row.blob(),
                    "even carrying the partition, the index stays smaller than the blob it describes: "
                            + (row.index() + row.partitionArray()) + " against " + row.blob());
        }

        // Direction across sizes: every figure here is per-element, so a tenfold project costs tenfold. Asserted
        // because the scaling to 250,935 and 503,497 below is only honest if the measurement is linear.
        Row small = rows.get(0);
        Row large = rows.get(1);
        assertEquals(small.indexPerElement(), large.indexPerElement(), 0.0001,
                "the index is per-element by construction; a drift here means it has gained a per-project part "
                        + "and the scaled columns stop being arithmetic");

        // The id shape is the whole spread, which is why both are measured. Direction only: a UUID is longer than
        // "e42" on any machine, and the point is that the design's cost is a property of the consumer's ids.
        Row shortIds = rows.stream().filter(r -> r.ids() == Ids.SHORT).reduce((a, b) -> b).orElseThrow();
        Row uuids = rows.stream().filter(r -> r.ids() == Ids.UUID).reduce((a, b) -> b).orElseThrow();
        assertTrue(uuids.idKeyedPerElement() > 3 * shortIds.idKeyedPerElement(),
                "the same design costs " + uuids.idKeyedPerElement() + " B/element on UUID ids against "
                        + shortIds.idKeyedPerElement() + " on short ones -- so a single-id-shape measurement of "
                        + "this question says nothing");
        assertTrue(uuids.idKeyedCatalog() > uuids.index(),
                "on the consumer's id shape the id-keyed catalog outgrows the whole four-array index, which is "
                        + "the cost SnapshotIndex dropped the ids to avoid");
    }

    private static Row measure(Ids ids, int elements) {
        Version version = versionWith(ids, elements);
        byte[] blob = CODEC.encode("p", version);
        SnapshotIndex index = CODEC.indexSnapshot("p", blob);
        assertEquals(elements, index.size());

        long idBytes = 0;
        for (int slot = 0; slot < index.size(); slot++) {
            idBytes += index.idAt(slot).value().getBytes(StandardCharsets.UTF_8).length;
        }
        return new Row(ids, elements, blob.length, index.bodyLength(), index.footprint(), idBytes);
    }

    private static void report(List<Row> rows) {
        System.out.printf("%n== What making a partition addressable costs ==========================%n%n");
        System.out.printf("%-14s %10s %12s %10s %9s %9s %9s %12s %9s%n",
                "ids", "elements", "blob", "index", "idx B/el", "+part[]", "slot-cat", "id-cat", "id-cat/el");
        for (Row r : rows) {
            System.out.printf("%-14s %,10d %,12d %,10d %9.1f %,9d %,9d %,12d %9.1f%n",
                    r.ids().label(), r.elements(), r.blob(), r.index(), r.indexPerElement(),
                    r.partitionArray(), r.slotKeyedCatalog(), r.idKeyedCatalog(), r.idKeyedPerElement());
        }

        Row basis = rows.stream().filter(r -> r.ids() == Ids.UUID).reduce((a, b) -> b).orElseThrow();
        System.out.printf("%n  per element, on the consumer's id shape (%.0f-byte ids):%n", basis.idLength());
        System.out.printf("      index now 16.0 B | + partition 4.0 B | slot-keyed catalog 4.0 B "
                + "| id-keyed catalog %.1f B%n", basis.idKeyedPerElement());

        System.out.printf("%n  scaled to the sizes the notes cite:%n");
        System.out.printf("%22s %14s %14s %16s%n", "", "index now", "+ partition", "id-keyed catalog");
        for (int n : new int[] {CONSUMER_LIBRARY, HEAP_DUMP}) {
            System.out.printf("%,22d %,11.1f MB %,11.1f MB %,13.1f MB%n", n,
                    16.0 * n / (1 << 20), 4.0 * n / (1 << 20), basis.idKeyedPerElement() * n / (1 << 20));
        }
        System.out.printf("%n  Reading: the fifth int[] and a slot-keyed catalog are the same four bytes, so the%n");
        System.out.printf("  index's size does not choose between them. What separates them is that the catalog%n");
        System.out.printf("  needs its own row and migration, and that a slot-keyed one is unreadable without the%n");
        System.out.printf("  index it parallels. Only the id-keyed form costs materially more -- by the ids, the%n");
        System.out.printf("  same thing SnapshotIndex dropped to get from ~56 MB to 8.%n%n");
    }

    /** A project of {@code elements} elements with one reference apiece, snapshotted at v1. */
    private static Version versionWith(Ids ids, int elements) {
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < elements; i++) {
            ModelElement element = ModelElement.create(ModelElementId.fromString(ids.of(i)), "Node");
            element.setAttribute("name", "element-" + i);
            if (i > 0) {
                element.references("parent").add(ModelElementId.fromString(ids.of(i - 1)));
            }
            project.addElement(element);
        }
        LogMessage log = new LogMessage("measure", Instant.ofEpochSecond(1), "snapshot");
        return new Version(VersionId.of("v1"), "trunk", 1, VersionId.of("v0"), null,
                new ChangePackage(List.of(), log), Snapshot.restored(project, ProjectDigest.of(project)));
    }
}
