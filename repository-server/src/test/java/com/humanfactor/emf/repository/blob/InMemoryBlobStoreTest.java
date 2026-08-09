package com.humanfactor.emf.repository.blob;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.humanfactor.emf.repository.api.BlobRef;

class InMemoryBlobStoreTest {

    private byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void identicalContentIsDeduplicated() {
        InMemoryBlobStore store = new InMemoryBlobStore();
        BlobRef a = store.put(bytes("hello"));
        BlobRef b = store.put(bytes("hello"));
        assertEquals(a, b, "same content → same content-addressed ref");
        assertArrayEquals(bytes("hello"), store.get(a));
    }

    @Test
    void gcRemovesUnreferencedBlobs() {
        InMemoryBlobStore store = new InMemoryBlobStore();
        BlobRef keep = store.put(bytes("keep"));
        BlobRef drop = store.put(bytes("drop"));

        int collected = store.gc(Set.of(keep));
        assertEquals(1, collected);
        assertTrue(store.contains(keep));
        assertFalse(store.contains(drop));
    }
}
