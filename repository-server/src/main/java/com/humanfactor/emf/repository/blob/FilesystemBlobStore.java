package com.humanfactor.emf.repository.blob;

import com.humanfactor.emf.repository.api.BlobRef;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Filesystem-backed, content-addressed {@link BlobStore} (spec §14.6) — a streaming persistence
 * backend for large binary values. Blobs live as files under a root directory, named by their
 * SHA-256 hash and sharded by a two-character prefix; the hash is computed <em>while streaming</em>
 * the upload to a temp file, which is then atomically moved into place, so a large blob is never
 * materialized whole in memory and identical content deduplicates to one file.
 *
 * <p>Reads stream too: {@link #open} returns an {@link InputStream} backed directly by the file.
 * Blobs are durable across process restarts (they are on disk), so this is the production-shaped
 * store the in-memory default stands in for. Uses only JDK APIs — no external dependency.
 */
public final class FilesystemBlobStore implements BlobStore {

    private final Path root;

    public FilesystemBlobStore(Path root) {
        this.root = root;
        try {
            Files.createDirectories(root);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot create blob store root " + root, e);
        }
    }

    @Override
    public BlobRef put(byte[] data) {
        return put(new ByteArrayInputStream(data));
    }

    /** Streams the blob straight to disk, hashing as it goes; deduplicates by content. */
    @Override
    public BlobRef put(InputStream data) {
        Path temp = null;
        try {
            temp = Files.createTempFile(root, "blob-", ".tmp");
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (OutputStream out = Files.newOutputStream(temp)) {
                new DigestInputStream(data, digest).transferTo(out); // does not close the caller's stream
            }
            String hash = HexFormat.of().formatHex(digest.digest());
            Path target = pathFor(hash);
            Files.createDirectories(target.getParent());
            if (Files.exists(target)) {
                Files.delete(temp); // dedup: identical content already stored
                // ...but the upload clock restarts: whoever just sent these bytes is about to reference them,
                // and gc() protects a blob by how recently it arrived. Best effort — a filesystem that refuses
                // the touch leaves the older timestamp, which only makes the blob collectable sooner.
                try {
                    Files.setLastModifiedTime(target, FileTime.from(Instant.now()));
                } catch (IOException cannotTouch) {
                    // see above
                }
            } else {
                moveIntoPlace(temp, target);
            }
            temp = null; // moved or deleted — nothing to clean up
            return new BlobRef(hash);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot store blob", e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // best-effort temp cleanup
                }
            }
        }
    }

    @Override
    public byte[] get(BlobRef ref) {
        Path path = pathFor(ref.hash());
        if (!Files.exists(path)) {
            return null;
        }
        try {
            return Files.readAllBytes(path);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read blob " + ref.hash(), e);
        }
    }

    /** Streams the blob out from disk (never buffered whole), or {@code null} if absent. */
    @Override
    public InputStream open(BlobRef ref) {
        Path path = pathFor(ref.hash());
        if (!Files.exists(path)) {
            return null;
        }
        try {
            return Files.newInputStream(path);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot open blob " + ref.hash(), e);
        }
    }

    @Override
    public boolean contains(BlobRef ref) {
        return Files.exists(pathFor(ref.hash()));
    }

    @Override
    public int gc(Set<BlobRef> reachable, Duration minimumAge) {
        Set<String> keep = new HashSet<>();
        for (BlobRef ref : reachable) {
            keep.add(ref.hash());
        }
        Instant cutoff = Instant.now().minus(minimumAge);
        // A zero grace means "reachability alone decides", which is what the seam documents and what an operator
        // who passes Duration.ZERO is asking for. It must NOT be implemented as "older than this instant": that
        // makes the answer depend on the filesystem's timestamp granularity, and on a filesystem coarser than the
        // microseconds between the write and this call — NTFS, and every network filesystem — a blob written a
        // moment ago has an mtime equal to or later than `now`, so nothing is ever collected and the collector
        // reports zero. Free on ext4, where nanosecond mtimes are always strictly in the past; a silent, total
        // leak everywhere else.
        boolean protectRecentUploads = !minimumAge.isZero();
        int[] collected = {0};
        try (Stream<Path> files = Files.walk(root)) {
            files.filter(Files::isRegularFile)
                    .filter(p -> isBlobFile(p.getFileName().toString()))
                    .filter(p -> !keep.contains(p.getFileName().toString()))
                    // a recent upload's commit may still be coming
                    .filter(p -> !protectRecentUploads || arrivedBefore(p, cutoff))
                    .forEach(p -> {
                        try {
                            Files.delete(p);
                            collected[0]++;
                        } catch (IOException e) {
                            throw new UncheckedIOException("cannot collect blob " + p, e);
                        }
                    });
        } catch (IOException e) {
            throw new UncheckedIOException("blob gc failed", e);
        }
        return collected[0];
    }

    // ---- helpers ---------------------------------------------------------------

    private Path pathFor(String hash) {
        return root.resolve(hash.substring(0, 2)).resolve(hash);
    }

    /**
     * Whether {@code blob} was last stored before {@code cutoff} — the age {@link #gc} protects a new upload by.
     *
     * <p>An unreadable timestamp counts as <em>old</em>. That is the wrong-looking direction and it is the right
     * one: the alternative is a blob that can never be collected because its mtime cannot be read, which turns a
     * transient filesystem problem into a permanent leak. Reachability is still the primary guard, so an
     * unreadable timestamp only removes the secondary protection from a blob nothing references.
     *
     * <p>The comparison is <b>not strict</b>, for the same reason a zero grace skips it entirely: a timestamp
     * exactly on the cutoff is one the grace has expired for, and deciding that boundary by whether the
     * filesystem happened to record the same instant would make collection depend on timestamp resolution.
     */
    private static boolean arrivedBefore(Path blob, Instant cutoff) {
        try {
            return !Files.getLastModifiedTime(blob).toInstant().isAfter(cutoff);
        } catch (IOException unreadable) {
            return true;
        }
    }

    private static boolean isBlobFile(String name) {
        return name.length() == 64 && name.chars().allMatch(c -> (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'));
    }

    private static void moveIntoPlace(Path temp, Path target) throws IOException {
        try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
