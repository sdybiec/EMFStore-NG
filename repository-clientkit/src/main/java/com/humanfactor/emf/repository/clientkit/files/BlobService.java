package com.humanfactor.emf.repository.clientkit.files;

import com.humanfactor.emf.repository.client.progress.Cancellation;
import com.humanfactor.emf.repository.client.progress.ProgressSink;
import com.humanfactor.emf.repository.client.progress.SafePoint;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The workbench view-model behind the navigator's file-attachment actions (milestone M9, drill-down
 * {@code vellum-rcp-file-attachments.md}). SWT-free and headless-testable over two seams — a {@link FileNodeStore}
 * (the versioned {@code File}-node references) and a {@link BlobTransport} (the content bytes) — plus a
 * {@link LocalBlobCache}.
 *
 * <p>The key idea (§1): the blob <em>content</em> lives in the content-addressed store; the project holds only a
 * {@code blobHash} reference on a {@code File} node. Attach hashes the bytes <em>client-side</em> — with the exact
 * algorithm the store uses (lowercase-hex SHA-256, {@link #sha256(byte[])}) — so the reference can be recorded and
 * the file opened immediately, even offline, and identical bytes deduplicate. Content uploads at <em>commit</em>
 * time ({@link #uploadPending()}), never on the attach itself:
 *
 * <ul>
 *   <li>{@link #attach} — hash, cache, record a {@code File} node; bytes stay cache-only (pending upload);</li>
 *   <li>{@link #open} — return cached bytes, else fetch once and cache;</li>
 *   <li>{@link #replace} — repoint at new bytes (a set-attribute change); old hash may become unreferenced;</li>
 *   <li>{@link #remove} — drop the reference (content lingers until server GC, §7);</li>
 *   <li>{@link #uploadPending} — before a commit, {@code putBlob} every referenced cache-only blob (dedup means
 *       re-attaching an identical file uploads nothing).</li>
 * </ul>
 *
 * <p>A node is "pending upload" (§9 badge) iff its bytes are in the local cache but not yet known on the server —
 * exactly the locally-created attachments a checkout never produces, so checked-out files are never mislabelled.
 *
 * <h2>In memory, or in a folder</h2>
 * Built without a folder, the service keeps bytes in a {@link LocalBlobCache}: whole blobs in memory, and content
 * attached but not yet uploaded is lost when the service is (a restart, or a second service for the same space).
 * Built with a {@link LocalBlobFolder}, it keeps them on disk and streams them in and out: pending content survives
 * a restart and is seen by every service over the same folder, and no operation holds a whole blob in memory when
 * the streaming methods ({@link #attach(String, String, InputStream, String)}, {@link #openStream},
 * {@link #replace(Attachment, InputStream)}) are used. An application with a durable workspace uses a folder.
 */
public final class BlobService {

    private final FileNodeStore store;
    private final BlobTransport transport;
    /** The in-memory cache, or {@code null} when the bytes are in {@link #folder}. */
    private final LocalBlobCache cache;
    /** The folder that holds the bytes, or {@code null} when they are in {@link #cache}. */
    private final LocalBlobFolder folder;
    /** In memory: hashes known to be present on the server (uploaded here, or fetched from there). */
    private final Set<String> onServer = ConcurrentHashMap.newKeySet();

    /** A service that keeps bytes in memory, for this service's life only. */
    public BlobService(FileNodeStore store, BlobTransport transport) {
        this.store = Objects.requireNonNull(store, "store");
        this.transport = Objects.requireNonNull(transport, "transport");
        this.cache = new LocalBlobCache();
        this.folder = null;
    }

    /** A service that keeps bytes in {@code folder}, streamed, and pending uploads across restarts. */
    public BlobService(FileNodeStore store, BlobTransport transport, LocalBlobFolder folder) {
        this.store = Objects.requireNonNull(store, "store");
        this.transport = Objects.requireNonNull(transport, "transport");
        this.cache = null;
        this.folder = Objects.requireNonNull(folder, "folder");
    }

    /** Lowercase-hex SHA-256 — the same content address the {@code BlobStore} computes (offline-safe, dedup). */
    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e); // never on a conformant JRE
        }
    }

    /**
     * Attaches {@code bytes} as {@code name} under {@code folderPath}: hashes and caches the content, then records a
     * {@code File} node referencing the hash. The bytes are not uploaded now — {@link #uploadPending()} pushes them
     * before the next commit. Returns the new attachment.
     */
    public Attachment attach(String folderPath, String name, byte[] bytes, String contentType) {
        Objects.requireNonNull(bytes, "bytes");
        if (folder != null) {
            return attach(folderPath, name, new ByteArrayInputStream(bytes), contentType);
        }
        String hash = sha256(bytes);
        cache.put(hash, bytes);
        return store.addFile(folderPath, name, hash, bytes.length, contentType);
    }

    /**
     * {@link #attach(String, String, byte[], String)} for content read from {@code content} to the end. With a
     * {@link LocalBlobFolder} the content is streamed to disk while it is hashed; in memory it is read whole.
     */
    public Attachment attach(String folderPath, String name, InputStream content, String contentType) {
        Objects.requireNonNull(content, "content");
        if (folder == null) {
            return attach(folderPath, name, readAll(content), contentType);
        }
        LocalBlobFolder.Stored stored = folder.addPending(content);
        return store.addFile(folderPath, name, stored.hash(), stored.size(), contentType);
    }

    /**
     * The bytes of {@code attachment} — from the local cache when present (immediate, works offline), otherwise
     * fetched once from the server and cached. Throws {@link BlobUnavailableException} if the blob is neither
     * cached nor on the server.
     */
    public byte[] open(Attachment attachment) {
        String hash = attachment.blobHash();
        if (folder != null) {
            try (InputStream in = openStream(attachment)) {
                return in.readAllBytes();
            } catch (IOException e) {
                throw new UncheckedIOException("cannot read attachment " + hash, e);
            }
        }
        byte[] cached = cache.get(hash);
        if (cached != null) {
            return cached;
        }
        byte[] fetched = transport.getBlob(hash);
        if (fetched == null) {
            throw new BlobUnavailableException(hash);
        }
        cache.put(hash, fetched);
        onServer.add(hash); // it came from the server, so it is there
        return fetched;
    }

    /**
     * Repoints {@code attachment} at new {@code bytes} (a Replace): hashes and caches the new content and records
     * the {@code blobHash}/size change. Returns the updated attachment; the previous hash may now be unreferenced
     * and eligible for GC once it is unreferenced across every retained version.
     */
    public Attachment replace(Attachment attachment, byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        if (folder != null) {
            return replace(attachment, new ByteArrayInputStream(bytes));
        }
        String hash = sha256(bytes);
        cache.put(hash, bytes);
        store.replace(attachment.id(), hash, bytes.length);
        return new Attachment(attachment.id(), attachment.name(), attachment.path(), hash, bytes.length,
                attachment.contentType());
    }

    /** {@link #replace(Attachment, byte[])} for content read from {@code content}, streamed with a folder. */
    public Attachment replace(Attachment attachment, InputStream content) {
        Objects.requireNonNull(content, "content");
        if (folder == null) {
            return replace(attachment, readAll(content));
        }
        LocalBlobFolder.Stored stored = folder.addPending(content);
        store.replace(attachment.id(), stored.hash(), stored.size());
        return new Attachment(attachment.id(), attachment.name(), attachment.path(), stored.hash(), stored.size(),
                attachment.contentType());
    }

    /**
     * {@link #open(Attachment)} as a stream: from the folder when present, otherwise fetched once into it, so the
     * blob is never held whole in memory. In memory, the cached or fetched bytes. The caller closes it.
     */
    public InputStream openStream(Attachment attachment) {
        if (folder == null) {
            return new ByteArrayInputStream(open(attachment));
        }
        String hash = attachment.blobHash();
        InputStream local = folder.open(hash);
        if (local != null) {
            return local;
        }
        if (!folder.addFetched(hash, out -> transport.getBlob(hash, out))) {
            throw new BlobUnavailableException(hash);
        }
        InputStream fetched = folder.open(hash);
        if (fetched == null) {
            throw new BlobUnavailableException(hash); // evicted between the fetch and the open
        }
        return fetched;
    }

    /** Removes {@code attachment}'s {@code File} node (a recorded delete). Content stays on the server until GC. */
    public void remove(Attachment attachment) {
        store.remove(attachment.id());
    }

    /** The attachments directly under {@code folderPath}. */
    public List<Attachment> list(String folderPath) {
        return store.list(folderPath);
    }

    /** The live footprint of the local attachment cache, in bytes — for storage accounting (ADR 0016 FO-1). */
    public long cacheBytes() {
        if (folder != null) {
            return folder.bytes();
        }
        return cache.bytes();
    }

    /**
     * Drops the local attachment cache — derived state (content-addressed bytes re-fetched or re-hashed on demand), so
     * this is a safe "clear caches" that never loses pending model edits. Pending <em>uploads</em> whose bytes were
     * cache-only are re-hashed from their source on the next attach/open. ADR 0016 FO-1 / phase 5.
     */
    public void clearCache() {
        if (folder != null) {
            folder.clearCache(); // pending content is the only copy: it stays
            return;
        }
        cache.clear();
    }

    /**
     * Whether {@code attachment}'s bytes are still only in the local cache and not yet on the server — the
     * "not-yet-uploaded" badge (§9). A checked-out attachment (bytes not locally cached) is never pending.
     */
    public boolean isPendingUpload(Attachment attachment) {
        String hash = attachment.blobHash();
        if (folder != null) {
            return folder.isPending(hash);
        }
        return cache.contains(hash) && !onServer.contains(hash);
    }

    /** How many distinct referenced blobs are still cache-only and awaiting upload. */
    public int pendingUploadCount() {
        int pending = 0;
        for (String hash : store.referencedHashes()) {
            if (folder != null ? folder.isPending(hash) : cache.contains(hash) && !onServer.contains(hash)) {
                pending++;
            }
        }
        return pending;
    }

    /**
     * Uploads every referenced, cache-only blob that is not yet on the server (call before a commit, §6). Dedup
     * makes re-attaching identical bytes upload nothing. Returns the number of blobs actually uploaded. Verifies
     * the server's returned hash matches the client-computed one, surfacing any hashing divergence rather than
     * committing a dangling reference.
     */
    public int uploadPending() {
        return uploadPending(ProgressSink.NONE);
    }

    /**
     * {@link #uploadPending()}, reporting each upload to {@code progress}.
     *
     * <h2>Why the pending set is computed before the loop</h2>
     * The obvious denominator is {@code referencedHashes().size()}, and it is the wrong one. Most referenced
     * hashes are already on the server or are checked-out blobs with no local bytes, so a bar over that total
     * races through the skips and then crawls — it would be counting the wrong thing quickly. The set is settled
     * first so the number the user sees is the number of uploads that will actually happen.
     *
     * <p>That costs one extra pass over a set of strings and buys a denominator that is true. It is also the only
     * point in this client where a determinate total is available before the work rather than after it, which is
     * why attachments are the first thing wired to the seam and an {@code update} is not.
     */
    public int uploadPending(ProgressSink progress) {
        return uploadPending(progress, Cancellation.NONE);
    }

    /**
     * {@link #uploadPending(ProgressSink)}, stoppable between uploads.
     *
     * <h2>Why stopping here is free, and why it throws</h2>
     * Blobs are content-addressed and the server deduplicates, so an uploaded blob stays uploaded and costs
     * nothing the second time; a blob not yet uploaded is still referenced by the pending change set, so the
     * next commit sends it. Nothing is half-done and nothing is undone — which is the test a safe point has to
     * pass. See {@link SafePoint#BETWEEN_ATTACHMENT_UPLOADS}.
     *
     * <p>It stops the <b>whole operation</b>, not just this loop, and that is deliberate. A caller that treated
     * a short upload as an ordinary return and went on to commit would reference bytes the server does not
     * have. The hash-match guard below cannot catch that, because the upload it would have checked never ran.
     * Throwing is what makes the safety claim true past the end of this method.
     */
    public int uploadPending(ProgressSink progress, Cancellation stop) {
        ProgressSink sink = ProgressSink.guarded(progress);
        Cancellation stopSignal = Cancellation.guarded(stop);
        List<String> pending = new ArrayList<>();
        for (String hash : store.referencedHashes()) {
            if (folder != null) {
                if (folder.isPending(hash)) {
                    pending.add(hash);
                }
                continue;
            }
            if (onServer.contains(hash)) {
                continue;
            }
            if (cache.get(hash) == null) {
                continue; // referenced but not local (e.g. a checked-out blob) — already on the server
            }
            pending.add(hash);
        }
        if (pending.isEmpty()) {
            return 0; // nothing to say, so nothing is said: an empty task is a flicker with no information in it
        }

        int uploaded = 0;
        sink.begin("Uploading attachments", pending.size());
        try {
            for (String hash : pending) {
                stopSignal.stopIfRequested(SafePoint.BETWEEN_ATTACHMENT_UPLOADS);
                String returned;
                if (folder != null) {
                    sink.step(shortHash(hash));
                    try (InputStream in = folder.open(hash)) {
                        if (in == null) {
                            continue; // gone between the two passes
                        }
                        returned = transport.putBlob(in); // streamed, never whole in memory
                    } catch (IOException e) {
                        throw new UncheckedIOException("cannot read attachment content " + hash, e);
                    }
                } else {
                    byte[] bytes = cache.get(hash);
                    if (bytes == null) {
                        continue; // evicted between the two passes — it was never ours to upload
                    }
                    sink.step(shortHash(hash));
                    returned = transport.putBlob(bytes);
                }
                if (!hash.equals(returned)) {
                    throw new IllegalStateException(
                            "blob hash mismatch on upload: computed " + hash + " but server returned " + returned);
                }
                if (folder != null) {
                    folder.uploaded(hash);
                } else {
                    onServer.add(hash);
                }
                uploaded++;
                sink.worked(1);
            }
        } finally {
            // In a finally because a hash mismatch throws from the middle of the loop, and a task left open is a
            // progress dialog that never closes over an operation that has already failed.
            sink.done();
        }
        return uploaded;
    }

    private static byte[] readAll(InputStream content) {
        try {
            return content.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read attachment content", e);
        }
    }

    /** Enough of a hash to tell two attachments apart in a status line, without filling it with hex. */
    private static String shortHash(String hash) {
        return hash.length() <= 12 ? hash : hash.substring(0, 12);
    }
}
