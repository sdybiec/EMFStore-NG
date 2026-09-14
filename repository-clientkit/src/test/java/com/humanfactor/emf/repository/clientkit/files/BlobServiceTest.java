package com.humanfactor.emf.repository.clientkit.files;

import com.humanfactor.emf.repository.client.progress.Cancellation;
import com.humanfactor.emf.repository.client.progress.OperationAbandoned;
import com.humanfactor.emf.repository.client.progress.ProgressSink;
import com.humanfactor.emf.repository.client.progress.SafePoint;
import com.humanfactor.emf.repository.model.ModelElementId;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless tests for the M9 {@link BlobService} over fake seams: cache-first Open (offline-safe), lazy fetch,
 * commit-time upload with dedup, the not-yet-uploaded badge, checkout not being mislabelled as pending, Replace,
 * Remove, and the client/server hash-match guard.
 */
class BlobServiceTest {

    private final FakeFileNodeStore store = new FakeFileNodeStore();
    private final FakeBlobTransport transport = new FakeBlobTransport();
    private final BlobService service = new BlobService(store, transport);

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void cacheBytesTracksTheAttachmentCacheAndClearCacheEmptiesIt() {
        service.attach("/assets", "a.bin", bytes("abc"), "application/octet-stream"); // 3 bytes
        service.attach("/assets", "b.bin", bytes("de"), "application/octet-stream"); // 2 bytes
        assertEquals(5, service.cacheBytes(), "the cache footprint sums the attached bytes");

        service.clearCache();
        assertEquals(0, service.cacheBytes(), "clearCache drops the derived attachment cache");
    }

    @Test
    void attachRecordsAReferenceAndCachesBytesForImmediateOfflineOpen() {
        byte[] content = bytes("hello world");
        Attachment a = service.attach("/assets", "hello.txt", content, "text/plain");

        assertEquals(BlobService.sha256(content), a.blobHash(), "the File node references the content hash");
        assertEquals(content.length, a.size());
        assertEquals(List.of(a), store.list("/assets"), "the reference is recorded in the structure");
        assertEquals(0, transport.puts, "attach uploads nothing — content goes at commit time");

        // Open serves from the local cache: no server round-trip, so it works offline.
        assertArrayEquals(content, service.open(a));
        assertEquals(0, transport.gets, "a cached blob is never fetched");
    }

    @Test
    void openFetchesFromServerOnceWhenNotCachedThenCaches() {
        // Simulate a checked-out attachment: the reference is in the structure, the bytes are only on the server.
        byte[] content = bytes("remote bytes");
        String hash = transport.seed(content);
        Attachment a = store.seedFile("/docs", "spec.pdf", hash, content.length, "application/pdf");

        assertArrayEquals(content, service.open(a), "first Open fetches from the server");
        assertEquals(1, transport.gets);
        assertArrayEquals(content, service.open(a), "second Open is served from the cache");
        assertEquals(1, transport.gets, "no re-fetch after the first Open");
    }

    @Test
    void openThrowsBlobUnavailableWhenNeitherCachedNorOnServer() {
        Attachment ghost = store.seedFile("/docs", "gone.bin", "deadbeef", 3, "application/octet-stream");
        BlobUnavailableException ex = assertThrows(BlobUnavailableException.class, () -> service.open(ghost));
        assertEquals("deadbeef", ex.hash());
    }

    @Test
    void uploadPendingPushesCacheOnlyBlobsAndDedupsIdenticalContent() {
        Attachment a = service.attach("/a", "one.txt", bytes("AAA"), "text/plain");
        Attachment b = service.attach("/a", "two.txt", bytes("BBB"), "text/plain");
        service.attach("/a", "dup.txt", bytes("AAA"), "text/plain"); // identical bytes to 'a' → same hash

        assertEquals(2, service.pendingUploadCount(), "three files but only two distinct blobs");
        assertEquals(2, service.uploadPending(), "uploads each distinct blob once (dedup)");
        assertEquals(2, transport.puts);

        assertEquals(0, service.uploadPending(), "already-uploaded blobs are not re-sent");
        assertEquals(2, transport.puts);
        assertTrue(transport.has(a.blobHash()) && transport.has(b.blobHash()));
    }

    /**
     * The declared safe point: stopping between two uploads leaves nothing half-done and undoes nothing.
     *
     * <p>Both halves of the sentence the user is shown are asserted here, because that sentence is what makes
     * the stop trustworthy — the already-uploaded blobs stay up (content-addressed, so they cost nothing twice)
     * and the rest stay pending for the next commit.
     */
    @Test
    void stoppingBetweenUploadsLeavesTheUploadedOnesUpAndTheRestPending() {
        service.attach("/a", "one.txt", bytes("AAA"), "text/plain");
        service.attach("/a", "two.txt", bytes("BBB"), "text/plain");
        service.attach("/a", "three.txt", bytes("CCC"), "text/plain");
        assertEquals(3, service.pendingUploadCount());

        // Pressed once the first blob is up. The check sits at the top of the loop, so the safe point is always
        // between two uploads and never inside one.
        Cancellation afterTheFirst = () -> transport.puts >= 1;

        OperationAbandoned stopped = assertThrows(OperationAbandoned.class,
                () -> service.uploadPending(ProgressSink.NONE, afterTheFirst));

        assertEquals(SafePoint.BETWEEN_ATTACHMENT_UPLOADS, stopped.safePoint());
        assertEquals(1, transport.puts, "the upload that had started finished; the next one never began");
        assertEquals(2, service.pendingUploadCount(), "the rest stay pending — the half the user has to believe");

        assertEquals(2, service.uploadPending(), "and the next call sends what was left, not everything again");
        assertEquals(3, transport.puts);
        assertEquals(0, service.pendingUploadCount());
    }

    /**
     * The task is closed on the way out.
     *
     * <p>Same reason the {@code finally} was written for the hash-mismatch throw: a progress dialog left open
     * over an operation that has already stopped is a workbench that looks hung at the moment the user asked it
     * to stop being busy.
     */
    @Test
    void anAbandonedUploadStillClosesItsProgressTask() {
        service.attach("/a", "one.txt", bytes("AAA"), "text/plain");
        service.attach("/a", "two.txt", bytes("BBB"), "text/plain");
        List<String> calls = new ArrayList<>();
        ProgressSink recording = new ProgressSink() {
            @Override public void begin(String task, int total) {
                calls.add("begin:" + total);
            }

            @Override public void done() {
                calls.add("done");
            }
        };

        assertThrows(OperationAbandoned.class,
                () -> service.uploadPending(recording, () -> transport.puts >= 1));

        assertEquals("begin:2", calls.get(0));
        assertEquals("done", calls.get(calls.size() - 1), "the task was closed even though the upload stopped");
    }

    @Test
    void aStopAlreadyAskedForUploadsNothingAtAll() {
        service.attach("/a", "one.txt", bytes("AAA"), "text/plain");

        assertThrows(OperationAbandoned.class, () -> service.uploadPending(ProgressSink.NONE, () -> true));

        assertEquals(0, transport.puts, "a stop asked for up front does not get one more blob in first");
        assertEquals(1, service.pendingUploadCount());
    }

    @Test
    void pendingBadgeIsTrueUntilUploadedThenFalse() {
        Attachment a = service.attach("/a", "f.txt", bytes("data"), "text/plain");
        assertTrue(service.isPendingUpload(a), "cache-only content is pending upload");
        assertEquals(1, service.pendingUploadCount());

        service.uploadPending();
        assertFalse(service.isPendingUpload(a), "once on the server it is no longer pending");
        assertEquals(0, service.pendingUploadCount());
    }

    @Test
    void checkedOutAttachmentIsNeverPendingAndIsNotReUploaded() {
        // On the server + referenced, but never attached locally (bytes not in this client's cache).
        byte[] content = bytes("checked out");
        String hash = transport.seed(content);
        Attachment a = store.seedFile("/docs", "readme.md", hash, content.length, "text/markdown");

        assertFalse(service.isPendingUpload(a), "a checked-out file is not a local pending upload");
        assertEquals(0, service.pendingUploadCount());
        assertEquals(0, service.uploadPending(), "its bytes are already remote — nothing to push");
        assertEquals(0, transport.puts);
    }

    @Test
    void replaceRepointsHashAndSizeAndIsPendingAgain() {
        Attachment a = service.attach("/a", "logo.png", bytes("v1"), "image/png");
        service.uploadPending();

        Attachment replaced = service.replace(a, bytes("version-2-bytes"));
        assertEquals(a.id(), replaced.id(), "same node");
        assertEquals(BlobService.sha256(bytes("version-2-bytes")), replaced.blobHash(), "repointed at new bytes");
        assertEquals("version-2-bytes".length(), replaced.size(), "size updated");
        assertTrue(service.isPendingUpload(replaced), "new content is pending upload");

        assertEquals(1, service.uploadPending(), "only the new blob is pushed (the old one was already up)");
        assertArrayEquals(bytes("version-2-bytes"), service.open(replaced));
    }

    @Test
    void removeDropsTheReferenceSoItIsNoLongerListedOrUploaded() {
        Attachment a = service.attach("/a", "temp.bin", bytes("scratch"), "application/octet-stream");
        service.remove(a);

        assertEquals(List.of(), service.list("/a"), "the File node is gone from the structure");
        assertFalse(store.referencedHashes().contains(a.blobHash()), "the hash is no longer referenced");
        assertEquals(0, service.uploadPending(), "a removed-before-commit attachment uploads nothing");
        assertEquals(0, transport.puts);
    }

    @Test
    void sha256MatchesTheStoreContentAddress() {
        // Lowercase-hex SHA-256 of the empty input — the canonical content address the BlobStore computes.
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                BlobService.sha256(new byte[0]));
    }

    @Test
    void uploadPendingSurfacesAClientServerHashMismatch() {
        transport.corruptNextHash = true;
        service.attach("/a", "f.txt", bytes("payload"), "text/plain");
        assertThrows(IllegalStateException.class, service::uploadPending);
    }

    // ---- fakes ---------------------------------------------------------------------------------------

    /** In-memory {@link FileNodeStore}: File nodes keyed by id, grouped by folder path. */
    private static final class FakeFileNodeStore implements FileNodeStore {
        private final Map<ModelElementId, Attachment> nodes = new LinkedHashMap<>();

        @Override
        public Attachment addFile(String folderPath, String name, String blobHash, long size, String contentType) {
            Attachment a = new Attachment(ModelElementId.create(), name, join(folderPath, name), blobHash, size,
                    contentType);
            nodes.put(a.id(), a);
            return a;
        }

        Attachment seedFile(String folderPath, String name, String blobHash, long size, String contentType) {
            return addFile(folderPath, name, blobHash, size, contentType);
        }

        @Override
        public void replace(ModelElementId id, String newBlobHash, long newSize) {
            Attachment old = nodes.get(id);
            nodes.put(id, new Attachment(id, old.name(), old.path(), newBlobHash, newSize, old.contentType()));
        }

        @Override
        public void remove(ModelElementId id) {
            nodes.remove(id);
        }

        @Override
        public List<Attachment> list(String folderPath) {
            List<Attachment> out = new ArrayList<>();
            for (Attachment a : nodes.values()) {
                if (a.path().equals(join(folderPath, a.name()))) {
                    out.add(a);
                }
            }
            return out;
        }

        @Override
        public Set<String> referencedHashes() {
            Set<String> hashes = new LinkedHashSet<>();
            for (Attachment a : nodes.values()) {
                hashes.add(a.blobHash());
            }
            return hashes;
        }

        private static String join(String folder, String name) {
            return folder.endsWith("/") ? folder + name : folder + "/" + name;
        }
    }

    /** In-memory content-addressed {@link BlobTransport} with call counters and a corruption switch. */
    private static final class FakeBlobTransport implements BlobTransport {
        private final Map<String, byte[]> server = new LinkedHashMap<>();
        private int puts;
        private int gets;
        private boolean corruptNextHash;

        /** Seeds content directly on the "server" (not a client upload) and returns its hash. */
        String seed(byte[] bytes) {
            String hash = BlobService.sha256(bytes);
            server.put(hash, bytes.clone());
            return hash;
        }

        boolean has(String hash) {
            return server.containsKey(hash);
        }

        @Override
        public String putBlob(byte[] bytes) {
            puts++;
            String hash = BlobService.sha256(bytes);
            server.put(hash, bytes.clone());
            if (corruptNextHash) {
                corruptNextHash = false;
                return "0000000000000000000000000000000000000000000000000000000000000000";
            }
            return hash;
        }

        @Override
        public byte[] getBlob(String hash) {
            gets++;
            byte[] bytes = server.get(hash);
            return bytes == null ? null : bytes.clone();
        }
    }

    @Test
    void cacheReturnsDefensiveCopies() {
        LocalBlobCache cache = new LocalBlobCache();
        byte[] original = bytes("mutable");
        cache.put("h", original);
        original[0] = 'X';
        assertFalse(cache.get("h")[0] == 'X', "cached bytes are isolated from the caller's array");
        byte[] fromCache = cache.get("h");
        fromCache[0] = 'Z';
        assertFalse(cache.get("h")[0] == 'Z', "reads return independent copies");
        assertNull(cache.get("absent"));
    }

    // ---- progress reporting (client-progress-and-cancellation.md §6 step 3) -----------------------------------

    /** What a {@link ProgressSink} was told, so the report can be asserted rather than eyeballed. */
    private static final class Recording implements ProgressSink {
        private final List<String> calls = new ArrayList<>();

        @Override public void begin(String task, int total) {
            calls.add("begin:" + total);
        }

        @Override public void worked(int units) {
            calls.add("worked:" + units);
        }

        @Override public void done() {
            calls.add("done");
        }
    }

    /**
     * The denominator counts the uploads that will happen, not every hash the project references.
     *
     * <p>The obvious total is {@code referencedHashes().size()} and it is the wrong one: blobs already on the
     * server, and checked-out blobs with no local bytes, are skipped. A bar over that total races through the
     * skips and then crawls, having counted the wrong thing quickly. Here two of three referenced blobs need no
     * upload, so a total of 3 would be a bar that is two-thirds finished before anything has been sent.
     */
    @Test
    void theReportedTotalIsWhatWillActuallyBeUploaded() {
        service.attach("/", "mine.txt", bytes("mine"), "text/plain");     // pending
        service.attach("/", "also.txt", bytes("also"), "text/plain");     // pending
        service.uploadPending();                                          // both are now known on the server
        service.attach("/", "third.txt", bytes("third"), "text/plain");   // the only pending one left

        Recording progress = new Recording();
        assertEquals(1, service.uploadPending(progress));

        assertEquals(List.of("begin:1", "worked:1", "done"), progress.calls,
                "one upload, so a total of one — not three, which is what referencedHashes() would have said");
    }

    /** Nothing pending means nothing said: an empty task is a flicker with no information in it. */
    @Test
    void anUploadWithNothingToDoOpensNoTask() {
        Recording progress = new Recording();

        assertEquals(0, service.uploadPending(progress));

        assertTrue(progress.calls.isEmpty(), "no begin, so no dialog appears and instantly vanishes");
    }

    /**
     * The task is closed even when the upload throws.
     *
     * <p>A hash mismatch throws from the middle of the loop, and a task left open is a progress dialog that never
     * closes over an operation that has already failed — the user's evidence that something went wrong replaced
     * by a spinner that never stops.
     */
    @Test
    void aFailedUploadStillClosesItsTask() {
        service.attach("/", "mine.txt", bytes("mine"), "text/plain");
        transport.corruptNextHash = true;
        Recording progress = new Recording();

        assertThrows(IllegalStateException.class, () -> service.uploadPending(progress));

        assertTrue(progress.calls.contains("done"), "the task closed despite the throw: " + progress.calls);
    }
}
