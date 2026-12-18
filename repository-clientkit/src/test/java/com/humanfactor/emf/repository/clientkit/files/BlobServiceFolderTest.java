package com.humanfactor.emf.repository.clientkit.files;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BlobService} over a {@link LocalBlobFolder}: content is streamed to and from disk, never through the
 * byte-array transport calls; content attached and not yet uploaded survives the service (a restart, or a second
 * service over the same folder, as the workbench's Commit and Sync build); clearing the cache keeps it.
 */
class BlobServiceFolderTest {

    @TempDir
    Path dir;

    private final BlobServiceTest.FakeFileNodeStore store = new BlobServiceTest.FakeFileNodeStore();
    private final StreamingTransport transport = new StreamingTransport();

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private BlobService service() {
        return new BlobService(store, transport, new LocalBlobFolder(dir.resolve("attachments")));
    }

    private static byte[] read(InputStream in) throws IOException {
        try (in) {
            return in.readAllBytes();
        }
    }

    @Test
    void attachStreamsToDiskAndOpensWithoutTheServer() throws Exception {
        byte[] content = bytes("hello world");
        BlobService service = service();
        Attachment a = service.attach("/assets", "hello.txt", new ByteArrayInputStream(content), "text/plain");

        assertEquals(BlobService.sha256(content), a.blobHash());
        assertEquals(content.length, a.size());
        assertTrue(Files.isRegularFile(dir.resolve("attachments/pending").resolve(a.blobHash())));
        assertArrayEquals(content, read(service.openStream(a)));
        assertArrayEquals(content, service.open(a));
        assertEquals(0, transport.gets);
        assertTrue(service.isPendingUpload(a));
    }

    @Test
    void pendingContentSurvivesTheServiceAndASecondServiceUploadsIt() throws Exception {
        byte[] content = bytes("attached before a restart");
        Attachment a = service().attach("/assets", "a.bin", new ByteArrayInputStream(content), null);

        BlobService afterRestart = service();
        assertTrue(afterRestart.isPendingUpload(a), "pending survives the service that attached it");
        assertEquals(1, afterRestart.pendingUploadCount());
        assertEquals(1, afterRestart.uploadPending());
        assertArrayEquals(content, transport.server.get(a.blobHash()));
        assertFalse(afterRestart.isPendingUpload(a));
        assertEquals(0, service().uploadPending(), "uploaded once, by whichever service ran first");
        assertTrue(Files.isRegularFile(dir.resolve("attachments/cache").resolve(a.blobHash())), "kept for Open");
    }

    @Test
    void openFetchesByStreamingIntoTheFolderOnce() throws Exception {
        byte[] content = bytes("remote bytes");
        String hash = transport.seed(content);
        Attachment a = store.seedFile("/docs", "spec.pdf", hash, content.length, "application/pdf");
        BlobService service = service();

        assertArrayEquals(content, read(service.openStream(a)));
        assertArrayEquals(content, read(service.openStream(a)));
        assertEquals(1, transport.gets, "fetched once, then read from disk");
        assertFalse(service.isPendingUpload(a), "fetched content is never pending");
        assertEquals(0, service.uploadPending());
    }

    @Test
    void contentThatIsNeitherHereNorOnTheServerIsUnavailable() {
        Attachment ghost = store.seedFile("/docs", "gone.bin", "ab".repeat(32), 3, null);
        assertThrows(BlobUnavailableException.class, () -> service().openStream(ghost));
    }

    @Test
    void fetchedContentWhoseHashDiffersIsRefused() {
        byte[] content = bytes("remote bytes");
        String hash = transport.seed(content);
        transport.server.put(hash, bytes("something else"));
        Attachment a = store.seedFile("/docs", "spec.pdf", hash, content.length, null);
        assertThrows(IllegalStateException.class, () -> service().openStream(a));
        assertFalse(Files.exists(dir.resolve("attachments/cache").resolve(hash)));
    }

    @Test
    void clearCacheDropsUploadedContentButKeepsPending() throws Exception {
        BlobService service = service();
        Attachment sent = service.attach("/assets", "sent.bin", new ByteArrayInputStream(bytes("sent")), null);
        service.uploadPending();
        Attachment kept = service.attach("/assets", "kept.bin", new ByteArrayInputStream(bytes("kept")), null);
        assertEquals(8, service.cacheBytes());

        service.clearCache();

        assertEquals(4, service.cacheBytes());
        assertTrue(service.isPendingUpload(kept), "the only copy of pending content stays");
        assertArrayEquals(bytes("sent"), read(service.openStream(sent)), "re-fetched from the server");
    }

    @Test
    void replaceStreamsTheNewContentAndIsPendingAgain() throws Exception {
        BlobService service = service();
        Attachment a = service.attach("/assets", "a.txt", new ByteArrayInputStream(bytes("v1")), "text/plain");
        service.uploadPending();
        Attachment b = service.replace(a, new ByteArrayInputStream(bytes("version 2")));
        assertEquals(BlobService.sha256(bytes("version 2")), b.blobHash());
        assertEquals(9, b.size());
        assertTrue(service.isPendingUpload(b));
        assertArrayEquals(bytes("version 2"), read(service.openStream(b)));
    }

    @Test
    void reattachingUploadedContentIsNotPending() {
        BlobService service = service();
        service.attach("/assets", "a.bin", new ByteArrayInputStream(bytes("same")), null);
        service.uploadPending();
        Attachment again = service.attach("/assets", "b.bin", new ByteArrayInputStream(bytes("same")), null);
        assertFalse(service.isPendingUpload(again), "the server has it already");
        assertEquals(1, transport.puts);
    }

    @Test
    void theByteArrayCallsGoThroughTheFolderToo() {
        BlobService service = service();
        Attachment a = service.attach("/assets", "a.bin", bytes("abc"), null);
        assertTrue(service.isPendingUpload(a));
        assertArrayEquals(bytes("abc"), service.open(a));
        assertEquals(1, service.uploadPending());
    }

    @Test
    void theCacheStaysWithinItsBudgetAndHalfWrittenFilesAreRemoved() throws Exception {
        Path folder = dir.resolve("small");
        LocalBlobFolder blobs = new LocalBlobFolder(folder, 10);
        BlobService service = new BlobService(store, transport, blobs);
        Attachment first = service.attach("/a", "1", new ByteArrayInputStream(bytes("123456")), null);
        Attachment second = service.attach("/a", "2", new ByteArrayInputStream(bytes("abcdef")), null);
        service.uploadPending();

        assertTrue(blobs.cacheBytes() <= 10, "evicted to the budget: " + blobs.cacheBytes());
        assertTrue(blobs.contains(first.blobHash()) != blobs.contains(second.blobHash()), "one evicted");
        Files.writeString(folder.resolve("pending").resolve("crash.tmp"), "half");
        new LocalBlobFolder(folder, 10);
        assertFalse(Files.exists(folder.resolve("pending").resolve("crash.tmp")));
    }

    /**
     * A content-addressed transport that only streams: the byte-array calls fail, so a test passes only if the
     * service never holds a whole blob to hand it over.
     */
    private static final class StreamingTransport implements BlobTransport {
        final Map<String, byte[]> server = new LinkedHashMap<>();
        int puts;
        int gets;

        String seed(byte[] bytes) {
            String hash = BlobService.sha256(bytes);
            server.put(hash, bytes.clone());
            return hash;
        }

        @Override
        public String putBlob(byte[] bytes) {
            throw new AssertionError("uploaded a whole byte array");
        }

        @Override
        public byte[] getBlob(String hash) {
            throw new AssertionError("downloaded a whole byte array");
        }

        @Override
        public String putBlob(InputStream in) {
            puts++;
            try {
                byte[] bytes = in.readAllBytes(); // the fake server's own copy
                String hash = BlobService.sha256(bytes);
                server.put(hash, bytes);
                return hash;
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }

        @Override
        public boolean getBlob(String hash, OutputStream sink) throws IOException {
            gets++;
            byte[] bytes = server.get(hash);
            if (bytes == null) {
                return false;
            }
            sink.write(bytes);
            return true;
        }
    }
}
