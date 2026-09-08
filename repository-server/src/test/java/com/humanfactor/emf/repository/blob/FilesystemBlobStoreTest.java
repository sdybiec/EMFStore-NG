package com.humanfactor.emf.repository.blob;

import com.humanfactor.emf.repository.api.BlobRef;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.time.Duration;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The filesystem-backed, content-addressed {@link BlobStore} (spec §14.6): a streaming persistence
 * backend that writes each blob to disk under its SHA-256 hash, deduplicates identical content to a
 * single file, streams large payloads without buffering them whole, and survives across store
 * instances over the same directory (durability). GC deletes only unreferenced blob files.
 */
class FilesystemBlobStoreTest {

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static long blobFileCount(Path root) throws Exception {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().length() == 64)
                    .count();
        }
    }

    @Test
    void contentRoundTripsAndSharesTheHashWithTheInMemoryStore(@TempDir Path dir) {
        FilesystemBlobStore fs = new FilesystemBlobStore(dir);
        BlobRef ref = fs.put(bytes("hello"));

        assertArrayEquals(bytes("hello"), fs.get(ref));
        assertTrue(fs.contains(ref));
        // Content addressing is store-independent: the disk store and the memory store agree.
        assertEquals(new InMemoryBlobStore().put(bytes("hello")), ref);
    }

    @Test
    void identicalContentDeduplicatesToOneFile(@TempDir Path dir) throws Exception {
        FilesystemBlobStore fs = new FilesystemBlobStore(dir);
        BlobRef a = fs.put(bytes("same"));
        BlobRef b = fs.put(bytes("same"));

        assertEquals(a, b);
        assertEquals(1, blobFileCount(dir), "identical content stored once");
    }

    @Test
    void streamsLargePayloadsUpAndDownWithoutBufferingWhole(@TempDir Path dir) throws Exception {
        FilesystemBlobStore fs = new FilesystemBlobStore(dir);
        byte[] big = new byte[5 * 1024 * 1024]; // 5 MiB
        for (int i = 0; i < big.length; i++) {
            big[i] = (byte) (i * 31 + 7);
        }

        BlobRef ref = fs.put(new ByteArrayInputStream(big));

        try (InputStream in = fs.open(ref)) {
            assertArrayEquals(big, in.readAllBytes());
        }
    }

    @Test
    void blobsAreDurableAcrossStoreInstancesOverTheSameDirectory(@TempDir Path dir) {
        BlobRef ref = new FilesystemBlobStore(dir).put(bytes("persisted"));

        // A fresh store over the same root sees the blob written on disk earlier.
        FilesystemBlobStore reopened = new FilesystemBlobStore(dir);
        assertTrue(reopened.contains(ref));
        assertArrayEquals(bytes("persisted"), reopened.get(ref));
    }

    @Test
    void missingBlobReadsAsNull(@TempDir Path dir) {
        FilesystemBlobStore fs = new FilesystemBlobStore(dir);
        BlobRef absent = new BlobRef("0".repeat(64));

        assertFalse(fs.contains(absent));
        assertNull(fs.get(absent));
        assertNull(fs.open(absent));
    }

    @Test
    void gcDeletesUnreferencedBlobFilesOnly(@TempDir Path dir) throws Exception {
        FilesystemBlobStore fs = new FilesystemBlobStore(dir);
        BlobRef keep = fs.put(bytes("keep"));
        BlobRef drop = fs.put(bytes("drop"));

        int collected = fs.gc(Set.of(keep), Duration.ZERO);

        assertEquals(1, collected);
        assertTrue(fs.contains(keep));
        assertFalse(fs.contains(drop));
        assertEquals(1, blobFileCount(dir));
    }

    @Test
    void gcIgnoresNonBlobFilesInTheRoot(@TempDir Path dir) throws Exception {
        FilesystemBlobStore fs = new FilesystemBlobStore(dir);
        BlobRef keep = fs.put(bytes("keep"));
        Files.write(dir.resolve("README"), bytes("not a blob")); // a stray file, wrong name shape

        fs.gc(List.of(keep).stream().collect(java.util.stream.Collectors.toSet()));

        assertTrue(fs.contains(keep));
        assertTrue(Files.exists(dir.resolve("README")), "non-blob files are left untouched");
    }
}
