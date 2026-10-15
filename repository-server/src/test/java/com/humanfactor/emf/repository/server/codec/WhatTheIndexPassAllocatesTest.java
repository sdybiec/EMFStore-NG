package com.humanfactor.emf.repository.server.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * What building a span index asks the allocator for, per element and per operation (ADR 0017 phase 9).
 *
 * <h2>Why this exists</h2>
 *
 * <p>Phase 1 chose to find element spans with the <b>real readers</b>: every element is decoded by the same code
 * a {@code decode} uses, measured, and dropped. The reason was that a second reader which only skipped the
 * format would be a second answer to "what are these bytes?", and the format must have one. The cost was
 * acknowledged in a sentence and never counted.
 *
 * <p>Phase 8 counted it by accident. A resolve that asks a column instead of decoding allocates 647 bytes per
 * element — almost exactly what the decode it replaced allocated — because the lazy path still decodes every
 * element to find where it ends. So the peak moved and the rate did not, and the ratio between the two arms was
 * 2× where the residency difference is a factor of forty.
 *
 * <p>This measured it on purpose, and separately for the two things the pass walks: a snapshot's elements, and
 * the change package that sits in front of them. Both were "decode and drop", and before this was measured
 * there was no reason to believe either dominated.
 *
 * <h2>What it said, and what it says now</h2>
 *
 * <p>Before phase 9, at 10,000 elements: <b>535 bytes per element</b> and <b>199 bytes per operation</b>, for a
 * total of <b>1.02× a full decode of the same blob</b>. The index pass cost marginally <em>more</em> garbage
 * than the decode it replaced. After threading {@code keep} through the leaf readers so the walk skips what it
 * will not keep: <b>50 bytes per element</b>, <b>0 per operation</b>, and <b>0.10× a decode</b>. What is left is
 * the index's own arrays and the transient {@code long[]} its sort runs over, which is the floor for an index
 * that is kept.
 *
 * <h2>Why the arms now name {@code decodeMaterialised} and what that run reported</h2>
 *
 * <p>The comparison arm was {@code codec.decode}, and the other half of ADR 0017 §5.2 took that name: a decode
 * now reads its snapshot through the blob, which <em>is</em> the index pass with the change package kept. So
 * both arms would have been the same walk, and the first run after that change said so — 502,632 bytes against
 * 503,232, the two guards below failing because the thing they compare had become one thing. The arm is the
 * materialising decode, which is what "a full decode" meant here all along.
 *
 * <p>That near-equality is worth keeping rather than only fixing. It is the same 1.02× phase 9 measured from
 * the other direction, and it is the price of the lazy decode stated plainly: <b>a lazy decode allocates what a
 * materialising one allocates, and retains a blob instead of a graph.</b> Allocation was never the thing that
 * exhausted the heap.
 *
 * <h2>How to read the numbers</h2>
 *
 * <p>{@code getThreadAllocatedBytes} counts what the thread asked for whether or not it survived, which is the
 * right unit for garbage. The assertions are shapes rather than thresholds — a byte count is machine-specific
 * and a threshold on one is a number pretending to be a claim — so each one says a thing that would still be
 * true on a different machine: that indexing costs much less than decoding, and that neither term is the whole.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class WhatTheIndexPassAllocatesTest {

    private static final LogMessage LOG = new LogMessage("tester", Instant.EPOCH, "test");

    /** Enough that per-element costs dominate the fixed ones, few enough to encode in a moment. */
    private static final int ELEMENTS = 10_000;

    /** The shape of an import commit: many operations in front of the snapshot (D-222 measured ~42,000). */
    private static final int OPERATIONS = 10_000;

    private final BinaryVersionCodec codec = new BinaryVersionCodec();

    @Test
    void almost_nothing_per_element_and_nothing_at_all_per_operation() {
        byte[] small = encoded(ELEMENTS, 1);
        byte[] importShaped = encoded(ELEMENTS, OPERATIONS);
        for (int i = 0; i < 2; i++) { // warm every path so no figure is a class-loading artefact
            codec.indexSnapshot("p", small);
            codec.indexSnapshot("p", importShaped);
            codec.decodeMaterialised("p", small);
            codec.decodeMaterialised("p", importShaped);
        }

        long indexing = allocatedBy(() -> codec.indexSnapshot("p", small));
        long indexingImport = allocatedBy(() -> codec.indexSnapshot("p", importShaped));
        long decoding = allocatedBy(() -> codec.decodeMaterialised("p", small));
        long decodingImport = allocatedBy(() -> codec.decodeMaterialised("p", importShaped));

        long perElement = indexing / ELEMENTS;
        long keptPerElement = codec.indexSnapshot("p", small).footprint() / ELEMENTS;
        long perOperationIndexed = (indexingImport - indexing) / (OPERATIONS - 1);
        long perOperationDecoded = (decodingImport - decoding) / (OPERATIONS - 1);

        System.out.printf("%n==== building a span index, %,d elements ====%n"
                        + "  index, 1-operation package     %,12d bytes  (%,d per element)%n"
                        + "  index, %,d-operation package %,12d bytes  (%,d per operation)%n"
                        + "  and the index it keeps                       (%,d per element)%n"
                        + "  a full decode, 1 operation     %,12d bytes  (%,d per element)%n"
                        + "  a full decode, %,d operations %,12d bytes  (%,d per operation)%n"
                        + "  index as a fraction of decode  %.2f%n",
                ELEMENTS, indexing, perElement,
                OPERATIONS, indexingImport, perOperationIndexed,
                keptPerElement,
                decoding, decoding / ELEMENTS,
                OPERATIONS, decodingImport, perOperationDecoded,
                (double) indexing / Math.max(1, decoding));

        // The strongest statement available, and the reason the two blobs are built rather than one: indexing a
        // snapshot behind 10,000 operations costs the same as indexing one behind a single operation, to the
        // byte. A package the pass keeps nothing of is not a cost at all.
        assertEquals(0, perOperationIndexed,
                "the index pass skips the change package, so its size cannot move the figure: " + indexing
                        + " against " + indexingImport);

        // The counter-arm. Without it a zero above could mean the two blobs are the same blob — a bug in
        // `encoded`, a package that never got written — and the test would be measuring nothing twice.
        assertTrue(perOperationDecoded > 50,
                "a decode of the same two blobs must differ, or they are not two blobs: " + perOperationDecoded
                        + " bytes per operation");

        assertTrue(indexing < decoding / 4,
                "indexing keeps 16 bytes an element where decoding keeps the element, and should now cost in "
                        + "proportion: " + indexing + " against " + decoding);

        // And the walk is no longer the cost: what is left is the index's own arrays plus the transient
        // `long[]` the sort runs over. If this starts failing, something is allocating per element again.
        assertTrue(perElement < 4 * keptPerElement,
                "the pass should allocate a small multiple of what it keeps (" + keptPerElement
                        + " bytes an element), not " + perElement);
    }

    /**
     * And the production path pays for the package too — which it no longer does.
     *
     * <p>{@code indexSnapshot} has no production caller; it is the seam phase 1's claim is tested through. The
     * resolve goes by {@code lazySnapshot}, and until phase 9 that returned a whole {@code Version}, so the
     * change package in front of the snapshot was decoded and handed over on every resolve. Measured at
     * <b>211 bytes per operation</b> — about 9 MB for one import-shaped commit, for a package the resolve does
     * not read, since it replays the versions <em>after</em> the snapshot and fetches those itself.
     *
     * <p>So the seam was narrowed to the snapshot. This test is what keeps it narrow: if {@code lazySnapshot}
     * ever starts materialising the package again, the per-operation figure stops being zero.
     */
    @Test
    void and_the_resolve_path_does_not_pay_for_the_package_it_does_not_read() {
        byte[] small = encoded(ELEMENTS, 1);
        byte[] importShaped = encoded(ELEMENTS, OPERATIONS);
        for (int i = 0; i < 2; i++) {
            codec.lazySnapshot("p", small);
            codec.lazySnapshot("p", importShaped);
        }

        long lazily = allocatedBy(() -> codec.lazySnapshot("p", small));
        long lazilyImport = allocatedBy(() -> codec.lazySnapshot("p", importShaped));
        long perOperation = (lazilyImport - lazily) / (OPERATIONS - 1);

        System.out.printf("%n==== the resolve's base read, %,d elements ====%n"
                        + "  lazySnapshot, 1 operation      %,12d bytes  (%,d per element)%n"
                        + "  lazySnapshot, %,d operations  %,12d bytes  (%,d per operation)%n",
                ELEMENTS, lazily, lazily / ELEMENTS, OPERATIONS, lazilyImport, perOperation);

        assertTrue(lazily / ELEMENTS < 100,
                "the element walk is shared with the index pass, so the per-element figure should match it: "
                        + lazily / ELEMENTS + " bytes an element");
        assertEquals(0, perOperation,
                "the resolve's base read must not materialise a package it never replays: " + lazily
                        + " against " + lazilyImport);
        assertTrue(codec.lazySnapshot("p", small).isPresent(),
                "and it must actually be returning a snapshot, or the zero above is a zero about nothing");
    }

    /**
     * And an escaped value is skipped rather than deserialized.
     *
     * <p>Its own test with its own fixture, because one Java-serialized value costs about 7 KB to decode and
     * would swamp the figures above while describing no library anyone has.
     *
     * <p><b>Here because a mutant survived.</b> Deserializing the value and then discarding it consumes exactly
     * the same bytes, so every correctness test stayed green — only an allocation figure can tell "skipped" from
     * "decoded and dropped", and before this there was no figure over a blob that had one.
     */
    @Test
    void and_an_escaped_value_is_skipped_rather_than_deserialized() {
        int elements = 2_000;
        byte[] withEscaped = encoded(elements, 1, true);
        for (int i = 0; i < 2; i++) {
            codec.indexSnapshot("p", withEscaped);
            codec.decodeMaterialised("p", withEscaped);
        }

        long indexing = allocatedBy(() -> codec.indexSnapshot("p", withEscaped));
        long decoding = allocatedBy(() -> codec.decodeMaterialised("p", withEscaped));

        System.out.printf("%n==== a snapshot whose elements carry an escaped value, %,d elements ====%n"
                        + "  index   %,12d bytes  (%,d per element)%n"
                        + "  decode  %,12d bytes  (%,d per element)%n",
                elements, indexing, indexing / elements, decoding, decoding / elements);

        assertTrue(decoding / elements > 1_000,
                "deserializing one escaped value an element is expensive, which is the premise: "
                        + decoding / elements + " bytes an element");
        assertTrue(indexing / elements < 100,
                "and the index pass must not pay it: " + indexing / elements + " bytes an element");
    }

    /** A version carrying a snapshot of {@code elements} elements behind a package of {@code operations}. */
    private byte[] encoded(int elements, int operations) {
        return encoded(elements, operations, false);
    }

    private byte[] encoded(int elements, int operations, boolean escaped) {
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < elements; i++) {
            ModelElement e = ModelElement.create(ModelElementId.fromString("e" + i), "Track");
            e.setAttribute("title", "A track title of a realistic length, number " + i);
            if (escaped) {
                // A value the format has no tag for, Java-serialized behind a length. Kept out of the
                // headline fixture because one of these costs about 7 KB to deserialize, which would swamp
                // every other figure and describe no real library.
                e.setAttribute("price", new java.math.BigDecimal("12.34"));
            }
            project.addElement(e);
        }
        List<AbstractOperation> ops = new ArrayList<>(operations);
        for (int i = 0; i < operations; i++) {
            ops.add(new AttributeOperation(ModelElementId.fromString("e" + (i % elements)),
                    "title", null, "edit " + i));
        }
        Version version = new Version(VersionId.of("v0"), "trunk", 0, null, null,
                new ChangePackage(ops, LOG), Snapshot.restored(project, null));
        return codec.encode("p", version);
    }

    private static long allocatedBy(Runnable work) {
        com.sun.management.ThreadMXBean threads =
                (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long id = Thread.currentThread().getId();
        long before = threads.getThreadAllocatedBytes(id);
        work.run();
        return threads.getThreadAllocatedBytes(id) - before;
    }

}
