package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.files.Attachment;
import com.humanfactor.emf.repository.clientkit.files.FileNodeStore;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The behavioural contract every {@link FileNodeStore} must satisfy (ADR 0004 conformance TCK). Extend it and
 * return the implementation under test from {@link #store()} — the in-memory fake or the production
 * {@code ProjectSpaceFileNodeStore} — and the same cases pin them to identical behaviour: add/list, referenced-hash
 * tracking, replace (repoint hash + size), and remove.
 *
 * <p>Operations are exercised at the project root ({@code "/"}); the seam does not create folders, so subfolder
 * placement is out of the shared contract. {@code path()} format is implementation-defined and only asserted
 * non-null — the guaranteed fields are name, blobHash, size, and contentType.
 */
public abstract class FileNodeStoreContract {

    private static final String HASH_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String HASH_B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

    /** The implementation under test. JUnit builds a fresh test instance per method, so this may hold fresh state. */
    protected abstract FileNodeStore store();

    @Test
    void addFileThenListReturnsItWithItsFields() {
        FileNodeStore store = store();
        Attachment added = store.addFile("/", "notes.txt", HASH_A, 3, "text/plain");

        assertNotNull(added.id());
        assertNotNull(added.path());
        assertEquals("notes.txt", added.name());
        assertEquals(HASH_A, added.blobHash());
        assertEquals(3, added.size());
        assertEquals("text/plain", added.contentType());

        List<Attachment> listed = store.list("/");
        assertTrue(listed.stream().anyMatch(a -> a.id().equals(added.id())
                && a.name().equals("notes.txt") && a.blobHash().equals(HASH_A) && a.size() == 3), "listed: " + listed);
    }

    @Test
    void referencedHashesReflectsTheCurrentFileNodes() {
        FileNodeStore store = store();
        store.addFile("/", "a.bin", HASH_A, 1, "application/octet-stream");
        assertTrue(store.referencedHashes().contains(HASH_A));
    }

    @Test
    void replaceRepointsTheHashAndSize() {
        FileNodeStore store = store();
        Attachment added = store.addFile("/", "logo.png", HASH_A, 3, "image/png");

        store.replace(added.id(), HASH_B, 9);

        Attachment after = store.list("/").stream().filter(a -> a.id().equals(added.id())).findFirst().orElseThrow();
        assertEquals(HASH_B, after.blobHash(), "repointed at the new bytes");
        assertEquals(9, after.size(), "size updated");
        assertTrue(store.referencedHashes().contains(HASH_B));
        assertFalse(store.referencedHashes().contains(HASH_A), "the old hash is no longer referenced");
    }

    @Test
    void removeDropsTheFileNode() {
        FileNodeStore store = store();
        Attachment added = store.addFile("/", "temp.dat", HASH_A, 4, "application/octet-stream");

        store.remove(added.id());

        assertTrue(store.list("/").stream().noneMatch(a -> a.id().equals(added.id())));
        assertFalse(store.referencedHashes().contains(HASH_A));
    }
}
