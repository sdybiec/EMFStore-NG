package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.api.BlobRef;
import com.humanfactor.emf.repository.blob.BlobStore;
import com.humanfactor.emf.repository.blob.FilesystemBlobStore;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's large-value story (spec §14.6): a book carries a big attachment — a cover scan — far too
 * large to inline as a model attribute. Instead the bytes go into a content-addressed {@link BlobStore}
 * (SHA-256, immutable, deduplicated), and the model holds only the compact {@link BlobRef} hash, so change
 * packages and snapshots stay lean. Here the store is a streaming, disk-backed {@link FilesystemBlobStore}
 * — the production backend — that never holds a whole blob in memory.
 *
 * <p>Identical content is stored once (two books sharing a cover reference one blob), the bytes round-trip
 * by value and by stream, and a blob no longer referenced by any element is reclaimed by GC against the
 * set of hashes the model still points at.
 */
class BlobStoreLargeValueSyncTest {

    private final ModelElementId book0 = ModelElementId.fromString("b0");
    private final ModelElementId book1 = ModelElementId.fromString("b1");

    @Test
    void aLargeValueIsStoredByReferenceDeduplicatedAndStreamedBack(@TempDir Path dir) throws Exception {
        BlobStore blobs = new FilesystemBlobStore(dir);
        byte[] cover = coverScan(1_000_000); // ~1 MB — too big to live in the model

        BlobRef ref = blobs.put(cover);
        // Content addressing → dedup: the same bytes (buffered or streamed) yield the same reference, stored once.
        assertEquals(ref, blobs.put(cover));
        assertEquals(ref, blobs.put(new ByteArrayInputStream(cover)));

        // The model references the compact hash, not the megabyte of pixels.
        ModelElement b0 = ModelElement.create(book0, "Book");
        b0.setAttribute("title", "Grimms' Fairy Tales");
        b0.setAttribute("coverImage", ref.hash());
        assertTrue(ref.hash().length() < cover.length / 1000); // the hash is tiny next to the blob

        // The bytes round-trip both by value and as a stream (the disk-backed store never buffers the whole blob).
        assertArrayEquals(cover, blobs.get(ref));
        try (var in = blobs.open(ref)) {
            assertArrayEquals(cover, in.readAllBytes());
        }
    }

    @Test
    void unreferencedBlobsAreReclaimedByGarbageCollection(@TempDir Path dir) {
        BlobStore blobs = new FilesystemBlobStore(dir);

        // Two books share one cover (dedup → a single blob); an old cover is left referenced by nobody.
        BlobRef shared = blobs.put(coverScan(500_000));
        BlobRef orphan = blobs.put(coverScan(400_000));
        InMemoryProject library = new InMemoryProject();
        library.addElement(cover(book0, "Grimms' Fairy Tales", shared));
        library.addElement(cover(book1, "German Legends", shared)); // same scan → same ref

        assertTrue(blobs.contains(shared));
        assertTrue(blobs.contains(orphan));

        // Reachable = every hash the model still points at; the shared cover appears once. GC reclaims the rest.
        Set<BlobRef> reachable = new java.util.HashSet<>();
        for (ModelElementId id : List.of(book0, book1)) {
            reachable.add(new BlobRef((String) library.element(id).getAttribute("coverImage")));
        }
        assertEquals(1, reachable.size()); // both books point at the one deduplicated cover
        // Duration.ZERO: this is a test of the KEEP-SET, and its blobs were created milliseconds ago, so the
        // upload grace that protects a just-uploaded attachment would protect these too and the assertion
        // would pass on an empty sweep. GcDoesNotCollectAnUncommittedUploadTest covers the grace itself.
        int collected = blobs.gc(reachable, java.time.Duration.ZERO);

        assertEquals(1, collected);                 // the orphaned cover
        assertTrue(blobs.contains(shared));         // still referenced by both books
        assertFalse(blobs.contains(orphan));        // reclaimed
    }

    // ---- helpers ---------------------------------------------------------------

    private ModelElement cover(ModelElementId id, String title, BlobRef ref) {
        ModelElement book = ModelElement.create(id, "Book");
        book.setAttribute("title", title);
        book.setAttribute("coverImage", ref.hash());
        return book;
    }

    /** Deterministic pseudo-image bytes of the requested size (no randomness → reproducible hashes). */
    private static byte[] coverScan(int size) {
        byte[] data = new byte[size];
        for (int i = 0; i < size; i++) {
            data[i] = (byte) (i * 31 + 7);
        }
        return data;
    }
}
