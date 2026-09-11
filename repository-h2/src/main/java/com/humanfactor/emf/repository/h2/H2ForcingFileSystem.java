package com.humanfactor.emf.repository.h2;

import org.h2.store.fs.FileBaseDefault;
import org.h2.store.fs.FilePath;
import org.h2.store.fs.FilePathWrapper;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.util.concurrent.atomic.AtomicLong;

/**
 * An H2 filesystem that <b>fsyncs every write</b>, so a file-backed H2 node survives a power cut.
 *
 * <h2>Why this is needed at all</h2>
 * H2 issues no {@code fsync} while committing, at any {@code WRITE_DELAY}. The setting governs how promptly
 * bytes are handed to the operating system, not whether they reach the disk — so a node survives a process
 * crash, where the kernel outlives it and flushes the page cache, and loses every acknowledged commit to a power
 * cut, where it does not. Measured in {@code H2PowerLossDurabilityTest}.
 *
 * <h2>Why every write, and not something cleverer</h2>
 * This layer sees <b>bytes at offsets</b>. It cannot see a commit, a transaction or a chunk boundary, because
 * those are concepts one level up — so "force on commit" is not expressible here and fsync-after-every-write is
 * the entire option space. Group commit is unavailable for the same reason: batching requires knowing where a
 * commit ends, and batching on a timer instead would reproduce {@code WRITE_DELAY}, which is what this exists
 * to escape.
 *
 * <h2>Why it is safe to impose durability from below</h2>
 * Forcing every write does not remove the failure; it changes which failure you get. A cut still lands
 * somewhere, and forcing makes a half-appended chunk <b>durable rather than absent</b> — so the store must now
 * recover <em>from</em> a partial state instead of never having seen it. That is only an improvement if the
 * layer above can recover from every prefix of its own writes.
 *
 * <p>H2 can. Verified by cutting power at every write position across a workload — 61 positions, each a fresh
 * database caught mid-chunk, between chunk and header, or during a shrink — with no acknowledged commit lost at
 * any of them, against 37 positions that lose data unforced. The design note is
 * {@code docs/design/the-forcing-filesystem.md}.
 *
 * <h2>Cost</h2>
 * About <b>3.2 fsyncs per acknowledged commit</b>. On a device where an fsync is ~1 ms that is a floor of a few
 * milliseconds on commit latency — a latency cost rather than a throughput one, since batching cannot hide it.
 * PostgreSQL buys the same guarantee for roughly one WAL sync per commit; the difference is the price of not
 * being able to see a transaction boundary.
 *
 * <h2>Using it</h2>
 * Set {@code vellum.db.force-writes=true} and put this module on the classpath. The launcher finds
 * {@link H2ForcingDurability} through the {@code StorageDurability} SPI and rewrites the JDBC URL to route
 * through the {@link #SCHEME} prefix. It does <b>not</b> replace {@code ;WRITE_DELAY=0}: the two are orthogonal,
 * one governing when H2 hands bytes over and the other what happens to them next, and forcing a store that is
 * still buffering internally just syncs less, later.
 */
public final class H2ForcingFileSystem extends FilePathWrapper {

    /** The URL prefix this registers, as in {@code jdbc:h2:file:vellumsync:/var/lib/vellum/db;WRITE_DELAY=0}. */
    public static final String SCHEME = "vellumsync";

    private static final AtomicLong FORCED_WRITES = new AtomicLong();

    private static volatile boolean registered;

    /**
     * Public because H2 instantiates one of these <b>per path</b>, reflectively, through
     * {@code FilePathWrapper.wrap}. A private constructor compiles, registers, and then fails at the first
     * open with {@code IllegalArgumentException: Path: vellumsync:/...} — the reflective construction wrapped
     * as a path error, which points at the URL rather than at the visibility that caused it.
     */
    public H2ForcingFileSystem() {
    }

    /**
     * Registers the scheme with H2, once per JVM.
     *
     * <p><b>This is a global side effect</b> — {@code FilePath.register} mutates a static registry shared by
     * every H2 database in the process. That is acceptable in a server, which owns its JVM, and is a real
     * hazard in an embedded host: an application that installs this has installed it for any other H2 database
     * it happens to open. The scheme is opt-in per URL rather than a blanket interception precisely to bound
     * that — registering it changes nothing until a URL asks for it.
     */
    public static synchronized void register() {
        if (!registered) {
            FilePath.register(new H2ForcingFileSystem());
            registered = true;
        }
    }

    /** Whether the scheme is registered in this JVM. */
    public static boolean isRegistered() {
        return registered;
    }

    /**
     * Writes that have been fsynced by this filesystem.
     *
     * <p>Exists so a deployment can prove the thing is actually engaged rather than configured. A durability
     * setting whose effect is invisible is one nobody can tell has stopped working.
     */
    public static long forcedWrites() {
        return FORCED_WRITES.get();
    }

    @Override
    public String getScheme() {
        return SCHEME;
    }

    @Override
    public FileChannel open(String mode) throws IOException {
        return new ForcingFileChannel(getBase().open(mode));
    }

    /** Delegates every operation, and fsyncs after each write before returning. */
    private static final class ForcingFileChannel extends FileBaseDefault {

        private final FileChannel delegate;

        ForcingFileChannel(FileChannel delegate) {
            this.delegate = delegate;
        }

        @Override
        public long size() throws IOException {
            return delegate.size();
        }

        @Override
        public int read(ByteBuffer dst, long position) throws IOException {
            return delegate.read(dst, position);
        }

        /**
         * The whole point: the write is not reported complete until it is on stable storage.
         *
         * <p>{@code force(false)} rather than {@code force(true)} — the file's data, not its metadata. H2
         * pre-allocates and rarely changes a length that matters to recovery, and metadata syncs are the
         * expensive half on most filesystems. A store that grew and lost the new length would present as a
         * short file, which MVStore already treats as a truncated tail.
         */
        @Override
        public int write(ByteBuffer src, long position) throws IOException {
            int written = delegate.write(src, position);
            delegate.force(false);
            FORCED_WRITES.incrementAndGet();
            return written;
        }

        @Override
        protected void implTruncate(long newSize) throws IOException {
            delegate.truncate(newSize);
            delegate.force(true); // a shrink is a length change, so this one does need the metadata
        }

        @Override
        public void force(boolean metaData) throws IOException {
            delegate.force(metaData);
        }

        /** Locking is an OS concern, not a durability one; {@code FileBase} stubs these, so delegate them. */
        @Override
        public FileLock tryLock(long position, long size, boolean shared) throws IOException {
            return delegate.tryLock(position, size, shared);
        }

        @Override
        public FileLock lock(long position, long size, boolean shared) throws IOException {
            return delegate.lock(position, size, shared);
        }

        @Override
        protected void implCloseChannel() throws IOException {
            delegate.close();
        }
    }
}
