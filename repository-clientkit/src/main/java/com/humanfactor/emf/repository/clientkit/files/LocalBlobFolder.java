package com.humanfactor.emf.repository.clientkit.files;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A project's attachment bytes on disk (drill-down {@code vellum-rcp-file-attachments.md} §4): the durable
 * counterpart of {@link LocalBlobCache}, for a {@link BlobService} that must not hold whole blobs in memory and
 * whose not-yet-uploaded content must survive a restart.
 *
 * <p>Two sub-folders, one file per content hash:
 * <ul>
 *   <li>{@code pending/} — content attached here and not yet uploaded. Never evicted and never cleared by
 *       {@link #clearCache()}: it is the only copy until {@link #uploaded(String)} moves it to the cache, so dropping
 *       it would leave a {@code File} node whose bytes exist nowhere;</li>
 *   <li>{@code cache/} — content known to be on the server (uploaded here, or fetched from there). Derived state,
 *       held under a byte budget by evicting the least-recently-used files, and safe to clear.</li>
 * </ul>
 *
 * <p>Bytes are streamed in and out and hashed while they are written, so no operation holds a whole blob in memory.
 * Each file is written to a temporary name in the same folder and renamed once complete, so a crash leaves either
 * the whole file or a temporary one that the next start ignores and removes. Content-addressing means a file never
 * goes stale; a file whose name is not a hash is ignored. Thread-safe: every operation is synchronized.
 */
public final class LocalBlobFolder {

    /** Default budget for {@code cache/}: content on disk that the server also has, so evicting it only costs a fetch. */
    public static final long DEFAULT_MAX_CACHE_BYTES = 1024L * 1024 * 1024;

    private static final String TEMPORARY_SUFFIX = ".tmp";
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");

    private final Path pending;
    private final Path cache;
    private final long maxCacheBytes;

    /** A folder whose cache is bounded at {@link #DEFAULT_MAX_CACHE_BYTES}. */
    public LocalBlobFolder(Path folder) {
        this(folder, DEFAULT_MAX_CACHE_BYTES);
    }

    /**
     * A folder whose {@code cache/} is bounded at {@code maxCacheBytes} (must be positive). Half-written files a
     * crash left behind are removed.
     */
    public LocalBlobFolder(Path folder, long maxCacheBytes) {
        Objects.requireNonNull(folder, "folder");
        if (maxCacheBytes <= 0) {
            throw new IllegalArgumentException("maxCacheBytes must be positive: " + maxCacheBytes);
        }
        this.pending = folder.resolve("pending");
        this.cache = folder.resolve("cache");
        this.maxCacheBytes = maxCacheBytes;
        try {
            Files.createDirectories(pending);
            Files.createDirectories(cache);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot create attachment folder " + folder, e);
        }
        removeTemporaries(pending);
        removeTemporaries(cache);
    }

    /** A hash and size of content just stored. */
    public record Stored(String hash, long size) {
    }

    /** Writes into a sink; the source of the bytes being stored. */
    @FunctionalInterface
    public interface Writer {
        /** Writes the content to {@code out}; returns {@code false} if there is no such content. */
        boolean writeTo(OutputStream out) throws IOException;
    }

    /**
     * Stores {@code content}, read to the end, as pending upload, hashing it as it is written.
     *
     * @return its hash and size
     */
    public synchronized Stored addPending(InputStream content) {
        Objects.requireNonNull(content, "content");
        Stored stored = write(pending, out -> {
            content.transferTo(out);
            return true;
        }, null);
        if (Files.isRegularFile(cache.resolve(stored.hash()))) {
            // Content the server already has: nothing to upload.
            deleteQuietly(pending.resolve(stored.hash()));
        }
        return stored;
    }

    /**
     * Stores content from the server in the cache: {@code writer} writes it, and it is kept only if its hash is
     * {@code hash}.
     *
     * @return {@code false} if {@code writer} had no content
     * @throws IllegalStateException if the content's hash is not {@code hash}
     */
    public synchronized boolean addFetched(String hash, Writer writer) {
        check(hash);
        if (Files.isRegularFile(pending.resolve(hash)) || Files.isRegularFile(cache.resolve(hash))) {
            return true;
        }
        Stored stored = write(cache, writer, hash);
        if (stored == null) {
            return false;
        }
        evictToBudget(hash);
        return true;
    }

    /** Opens {@code hash}'s content, pending or cached, or returns {@code null} if this folder lacks it. */
    public synchronized InputStream open(String hash) {
        Path file = file(hash);
        if (file == null) {
            return null;
        }
        try {
            if (file.startsWith(cache)) {
                Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis())); // most recently used
            }
            return Files.newInputStream(file);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read attachment content " + hash, e);
        }
    }

    /** Whether this folder holds {@code hash}'s content, pending or cached. */
    public synchronized boolean contains(String hash) {
        return file(hash) != null;
    }

    /** Whether {@code hash}'s content is held here waiting for upload. */
    public synchronized boolean isPending(String hash) {
        return HASH.matcher(hash).matches() && Files.isRegularFile(pending.resolve(hash));
    }

    /** The hashes of the content waiting for upload. */
    public synchronized Set<String> pendingHashes() {
        Set<String> hashes = new LinkedHashSet<>();
        for (Path file : list(pending)) {
            hashes.add(file.getFileName().toString());
        }
        return hashes;
    }

    /** {@code hash}'s content reached the server: it moves from pending to the cache. */
    public synchronized void uploaded(String hash) {
        check(hash);
        Path from = pending.resolve(hash);
        if (!Files.isRegularFile(from)) {
            return;
        }
        try {
            move(from, cache.resolve(hash));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot move uploaded content " + hash + " to the cache", e);
        }
        evictToBudget(hash);
    }

    /** The bytes held, pending and cached. */
    public synchronized long bytes() {
        return size(list(pending)) + size(list(cache));
    }

    /** The bytes held in the cache, which {@link #clearCache()} can drop. */
    public synchronized long cacheBytes() {
        return size(list(cache));
    }

    /** Drops the cache; pending content stays. Returns the bytes dropped. */
    public synchronized long clearCache() {
        long dropped = 0;
        for (Path file : list(cache)) {
            long size = sizeOf(file);
            try {
                Files.deleteIfExists(file);
                dropped += size;
            } catch (IOException e) {
                // a file in use stays; it is derived state and a later clear drops it
            }
        }
        return dropped;
    }

    /** The cache's byte budget. */
    public long maxCacheBytes() {
        return maxCacheBytes;
    }

    // --- Internals ---

    private Path file(String hash) {
        if (!HASH.matcher(hash).matches()) {
            return null;
        }
        Path file = pending.resolve(hash);
        if (Files.isRegularFile(file)) {
            return file;
        }
        file = cache.resolve(hash);
        return Files.isRegularFile(file) ? file : null;
    }

    /**
     * Writes {@code writer}'s content to a temporary file in {@code folder}, hashing it, and renames it to its hash.
     *
     * @param expected the hash the content must have, or {@code null} for any
     * @return what was stored, or {@code null} if the writer had no content
     */
    private Stored write(Path folder, Writer writer, String expected) {
        Path temporary = null;
        try {
            temporary = Files.createTempFile(folder, "incoming", TEMPORARY_SUFFIX);
            MessageDigest digest = sha256();
            boolean found;
            long size;
            try (CountingOutputStream counted = new CountingOutputStream(Files.newOutputStream(temporary));
                    DigestOutputStream out = new DigestOutputStream(counted, digest)) {
                found = writer.writeTo(out);
                out.flush();
                size = counted.count;
            }
            if (!found) {
                return null;
            }
            String hash = HexFormat.of().formatHex(digest.digest());
            if (expected != null && !expected.equals(hash)) {
                throw new IllegalStateException("content fetched as " + expected + " hashes to " + hash);
            }
            Path target = folder.resolve(hash);
            if (Files.isRegularFile(target)) {
                return new Stored(hash, size); // identical content is already here
            }
            move(temporary, target);
            return new Stored(hash, size);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot store attachment content in " + folder, e);
        } finally {
            deleteQuietly(temporary);
        }
    }

    private void evictToBudget(String keep) {
        List<Path> files = list(cache);
        long total = size(files);
        if (total <= maxCacheBytes) {
            return;
        }
        files.sort(Comparator.comparing(LocalBlobFolder::lastModified));
        for (Path file : files) {
            if (total <= maxCacheBytes) {
                break;
            }
            if (file.getFileName().toString().equals(keep)) {
                continue; // the content just added is kept, even when it alone exceeds the budget
            }
            long size = sizeOf(file);
            try {
                Files.deleteIfExists(file);
                total -= size;
            } catch (IOException e) {
                // a file in use stays until the next eviction
            }
        }
    }

    private static List<Path> list(Path folder) {
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(folder)) {
            for (Path file : stream) {
                if (HASH.matcher(file.getFileName().toString()).matches() && Files.isRegularFile(file)) {
                    files.add(file);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot list attachment content in " + folder, e);
        }
        return files;
    }

    private static void removeTemporaries(Path folder) {
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(folder, "*" + TEMPORARY_SUFFIX)) {
            for (Path file : stream) {
                deleteQuietly(file);
            }
        } catch (IOException e) {
            // leftovers only cost space
        }
    }

    private static long size(List<Path> files) {
        long total = 0;
        for (Path file : files) {
            total += sizeOf(file);
        }
        return total;
    }

    private static long sizeOf(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            return 0;
        }
    }

    private static FileTime lastModified(Path file) {
        try {
            return Files.getLastModifiedTime(file);
        } catch (IOException e) {
            return FileTime.fromMillis(0);
        }
    }

    private static void move(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void check(String hash) {
        if (hash == null || !HASH.matcher(hash).matches()) {
            throw new IllegalArgumentException("not a content hash: " + hash);
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e); // never on a conformant JRE
        }
    }

    private static void deleteQuietly(Path file) {
        if (file != null) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException e) {
                // a temporary file: the next start removes it
            }
        }
    }

    /** Counts the bytes written through it. */
    private static final class CountingOutputStream extends java.io.FilterOutputStream {
        long count;

        CountingOutputStream(OutputStream out) {
            super(out);
        }

        @Override
        public void write(int b) throws IOException {
            out.write(b);
            count++;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
            count += len;
        }
    }
}
