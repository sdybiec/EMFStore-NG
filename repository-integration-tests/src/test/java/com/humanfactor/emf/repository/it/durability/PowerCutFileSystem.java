package com.humanfactor.emf.repository.it.durability;

import org.h2.store.fs.FileBaseDefault;
import org.h2.store.fs.FilePath;
import org.h2.store.fs.FilePathWrapper;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * An H2 filesystem that models the one thing {@code SIGKILL} cannot: <b>the operating system's page cache</b>.
 *
 * <h2>Why SIGKILL is not a power-loss test</h2>
 * Killing a JVM kills the process and leaves the kernel running, so every byte the process had {@code write()}n
 * is still in the page cache and the kernel flushes it afterwards. A {@code SIGKILL} test therefore proves the
 * database <em>issued</em> its writes. It cannot distinguish that from the database having also <b>forced</b>
 * them, because on that failure the two look identical.
 *
 * <p>Power loss kills the kernel too. Only what reached stable storage survives — which is what
 * {@code force()}/{@code fsync} is for, and which is the entire difference between the two failures.
 *
 * <p>This is the gap {@code deployment-sizing-and-tuning.md} §4 names: H2 at {@code WRITE_DELAY=0} was verified
 * against {@code SIGKILL} and never against power loss, while PostgreSQL's {@code synchronous_commit} fsyncs
 * WAL — so part of PostgreSQL's measured cost may be a guarantee rather than overhead, and the comparison that
 * would say so had not been run.
 *
 * <h2>How it works</h2>
 * Registered as the {@code powercut:} scheme, it wraps a real disk path. A write does <b>not</b> reach the
 * underlying file; it is buffered as a pending operation, and reads see the buffer overlaid on the file so the
 * running database behaves exactly as normal. Only {@link PowerCutFileChannel#force} replays the buffer into
 * the real file and fsyncs it.
 *
 * <p>So the bytes on disk <em>are</em> the stable image, by construction. {@link #cutPower()} needs no
 * bookkeeping of its own: it abandons every open channel, discarding whatever was never forced. Reopening the
 * database then sees precisely what a machine losing power would have seen.
 *
 * <p>{@code close()} deliberately does not force, because {@code close(2)} does not fsync. A test that let
 * close imply durability would pass on a database that never fsynced at all.
 *
 * <h2>What it does not model</h2>
 * A disk whose own write cache lies about completed flushes, and torn sectors — a force is all-or-nothing here,
 * where real hardware can leave a half-written 4 KB page. Both make this an <b>optimistic</b> model: it can show
 * that a configuration loses acknowledged data, and it cannot certify that one does not. That asymmetry is the
 * right way round for the question being asked, and it bounds what a green run means.
 */
public final class PowerCutFileSystem extends FilePathWrapper {

    /** The registered scheme. A URL reads {@code jdbc:h2:file:powercut:/path/to/db}. */
    public static final String SCHEME = "powercut";

    private static final List<PowerCutFileChannel> OPEN = Collections.synchronizedList(new ArrayList<>());

    /**
     * The page cache, keyed by path — <b>not</b> by open channel.
     *
     * <p>This was per-channel at first, and the control arm is what found it: with {@code force()} neutered the
     * database could not even be created, because H2 closes and reopens its files between connections and each
     * reopen was starting from the empty stable image. A real page cache belongs to the <em>file</em> and
     * survives {@code close()} — that is precisely why {@code close(2)} not fsyncing is a hazard rather than a
     * curiosity. Modelling it per channel made every close behave like a power cut, which would have made the
     * positive result unsound for a reason nothing in it could show.
     */
    private static final java.util.Map<String, FileImage> IMAGES = new java.util.concurrent.ConcurrentHashMap<>();
    private static final AtomicLong FORCES = new AtomicLong();
    private static final AtomicLong BYTES_WRITTEN = new AtomicLong();
    private static final AtomicLong BYTES_FORCED = new AtomicLong();

    /** When true, {@code force()} is a no-op — the control arm, standing in for a filesystem that never fsyncs. */
    private static volatile boolean forceDisabled;

    /**
     * When true, every {@code write} promotes immediately — the <b>forcing filesystem</b>.
     *
     * <p>A {@code FilePath} layer sees bytes, not transactions, so this is the only thing "bind a forcing
     * filesystem" can mean: fsync after every write. It is the strongest durability a filesystem can impose on
     * a database that is not asking for it, and the interesting question is whether strongest is
     * <em>sufficient</em> — a database can still be left mid-structure, and bytes being durable is not the same
     * as the structure being recoverable.
     */
    private static volatile boolean forceEveryWrite;

    /** Writes remaining before an armed cut fires, or {@code -1} when no cut is armed. */
    private static final AtomicLong WRITES_UNTIL_CUT = new AtomicLong(-1);

    private static final AtomicLong AUTO_FORCES = new AtomicLong();

    private static PowerCutFileSystem registered;

    /**
     * Background thread deaths this harness caused and absorbed, since {@link #install()}.
     *
     * <p>Not cleared by {@link #reset()} on purpose: a sweep resets between positions, and the interesting
     * number is the total for the whole installed window.
     */
    private static final AtomicLong ABSORBED = new AtomicLong();

    private static Thread.UncaughtExceptionHandler handlerBeforeInstall;

    public static synchronized void install() {
        if (registered == null) {
            registered = new PowerCutFileSystem();
            FilePath.register(registered);
            handlerBeforeInstall = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler(PowerCutFileSystem::absorbOrDelegate);
        }
        ABSORBED.set(0);
        reset();
    }

    public static synchronized void uninstall() {
        if (registered != null) {
            FilePath.unregister(registered);
            registered = null;
            Thread.setDefaultUncaughtExceptionHandler(handlerBeforeInstall);
            handlerBeforeInstall = null;
        }
        reset();
    }

    /** How many background thread deaths this harness caused and absorbed since {@link #install()}. */
    public static long absorbedBackgroundFailures() {
        return ABSORBED.get();
    }

    /**
     * <b>Absorbs a background thread's death when this harness caused it, and delegates everything else.</b>
     *
     * <h2>What it is for</h2>
     * Cutting power means marking an open channel dead, and H2 has threads of its own. Its LOB cleaner can be
     * mid-task when the cut lands, so it writes, gets {@link ClosedChannelException} from
     * {@code PowerCutFileChannel.checkAlive}, and dies — on a thread no test body can wrap. The JVM's default
     * handler then prints {@code Exception in thread "H2-lob-cleaner" …} with a hundred frames under it, into
     * the log of a test that passed, whose whole subject is that the channel dies mid-write.
     *
     * <p><b>It is intermittent, which is worse than constant.</b> It needs H2's cleanup to be in flight at the
     * moment of the cut, so it appears in some runs and not others: a full reactor run on this commit printed
     * it zero times while the report that prompted this fix showed three. Noise that comes and goes teaches a
     * reader that the build is unreliable rather than that one thread complained.
     *
     * <h2>Why it keys on the exception and not the thread name</h2>
     * {@code ClosedChannelException} out of our own channel can only come from a cut this harness fired — the
     * channel does not exist unless this filesystem is installed. Matching {@code "H2-"} in a thread name
     * would be guessing at H2's internals instead, and would absorb a genuine H2 failure that happened to
     * land on the same pool.
     *
     * <p>Anything else is handed to whatever handler was in place before {@link #install()}, or printed the
     * way the JVM would have printed it. <b>A thread dying for a reason this harness did not cause stays
     * exactly as loud as it was.</b>
     */
    private static void absorbOrDelegate(Thread thread, Throwable failure) {
        if (weKilledTheChannelUnderIt(failure)) {
            ABSORBED.incrementAndGet();
            return;
        }
        Thread.UncaughtExceptionHandler previous = handlerBeforeInstall;
        if (previous != null) {
            previous.uncaughtException(thread, failure);
            return;
        }
        System.err.print("Exception in thread \"" + thread.getName() + "\" ");
        failure.printStackTrace(System.err);
    }

    /** Whether a dead channel of ours is anywhere in the cause chain; bounded, because a cause can cycle. */
    private static boolean weKilledTheChannelUnderIt(Throwable failure) {
        Throwable cause = failure;
        for (int depth = 0; cause != null && depth < 32; depth++) {
            if (cause instanceof ClosedChannelException) {
                return true;
            }
            cause = cause.getCause() == cause ? null : cause.getCause();
        }
        return false;
    }

    /** Clears counters, the page cache and open channels, between cases. */
    public static void reset() {
        OPEN.clear();
        IMAGES.clear();
        FORCES.set(0);
        BYTES_WRITTEN.set(0);
        BYTES_FORCED.set(0);
        AUTO_FORCES.set(0);
        WRITES_UNTIL_CUT.set(-1);
        forceDisabled = false;
        forceEveryWrite = false;
    }

    /**
     * Cuts power: every open channel is abandoned, so everything written and not forced is gone.
     *
     * <p>No data is discarded here explicitly, because none was ever written to the real file except by a
     * force. The channels are marked dead so a later write from a still-running thread cannot resurrect the
     * database after the machine it was on has stopped.
     */
    public static void cutPower() {
        synchronized (OPEN) {
            for (PowerCutFileChannel channel : OPEN) {
                channel.die();
            }
            OPEN.clear();
        }
        // Dropping the page cache is the cut: the next open reloads from the real file, which holds exactly
        // what was forced.
        IMAGES.clear();
    }

    /**
     * Drops the page cache without killing the channels — the cut after a clean shutdown has already closed
     * them. Kept separate from {@link #cutPower()} so the ordinary cut still proves it kills live channels.
     */
    public static void cutPowerKeepingChannels() {
        IMAGES.clear();
    }

    /**
     * Makes {@code force()} a no-op for the rest of the case — a filesystem that acknowledges an fsync and does
     * not perform one.
     *
     * <p>This is the control arm. Without it a green run cannot be distinguished from a harness that is unable
     * to lose anything, which is the failure this whole package exists to rule out.
     */
    public static void disableForce() {
        forceDisabled = true;
    }

    /** Turns on the forcing filesystem: every write is promoted to stable storage as it is made. */
    public static void forceEveryWrite() {
        forceEveryWrite = true;
    }

    /**
     * Arms a cut that fires <b>after {@code writes} more writes</b>, wherever that lands.
     *
     * <p>A cut taken between operations only ever finds the store at rest, which is the easy case and the one a
     * database is most likely to survive. This fires inside a write sequence — a chunk half-appended, a header
     * not yet updated — which is where a durability claim is actually tested. It is the same arrangement the
     * client-side power-cut axis uses, and for the same reason: the interesting states are the ones nobody
     * thought to enumerate.
     */
    public static void armCutAfterWrites(long writes) {
        WRITES_UNTIL_CUT.set(writes);
    }

    /** Whether an armed cut actually fired. A cut that never trips proves nothing. */
    public static boolean armedCutFired() {
        return WRITES_UNTIL_CUT.get() == 0;
    }

    /** How many promotions the forcing filesystem performed — the fsync count an operator would pay. */
    public static long autoForceCount() {
        return AUTO_FORCES.get();
    }

    public static long forceCount() {
        return FORCES.get();
    }

    public static long bytesWritten() {
        return BYTES_WRITTEN.get();
    }

    public static long bytesForced() {
        return BYTES_FORCED.get();
    }

    @Override
    public String getScheme() {
        return SCHEME;
    }

    @Override
    public FileChannel open(String mode) throws IOException {
        FileChannel stable = getBase().open(mode);
        FileImage image = IMAGES.computeIfAbsent(getBase().toString(), key -> FileImage.loadFrom(stable));
        PowerCutFileChannel channel = new PowerCutFileChannel(stable, image);
        OPEN.add(channel);
        return channel;
    }

    /** One file's volatile contents: what the process can see, and what is not yet on the disk. */
    static final class FileImage {

        private static final int MAX_BYTES = 512 * 1024 * 1024;

        private byte[] bytes;
        private int size;
        // A single merged dirty interval, not a set of ranges. It can only over-estimate what changed, so a
        // force writes at least everything it must — the failure mode is slow, never lossy.
        private int dirtyLow = Integer.MAX_VALUE;
        private int dirtyHigh = -1;

        static FileImage loadFrom(FileChannel stable) {
            try {
                FileImage image = new FileImage();
                int size = (int) stable.size();
                image.bytes = new byte[Math.max(size, 64 * 1024)];
                image.size = size;
                ByteBuffer initial = ByteBuffer.wrap(image.bytes, 0, size);
                while (initial.hasRemaining() && stable.read(initial, initial.position()) > 0) {
                    // fill from the stable image — after a cut this is all that is left
                }
                return image;
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }

        synchronized void grow(int needed) {
            if (needed <= bytes.length) {
                return;
            }
            if (needed > MAX_BYTES) {
                throw new IllegalStateException("power-cut file grew past " + MAX_BYTES + " bytes");
            }
            byte[] bigger = new byte[Math.max(needed, Math.min(MAX_BYTES, bytes.length * 2))];
            System.arraycopy(bytes, 0, bigger, 0, size);
            bytes = bigger;
        }
    }

    /**
     * The channel: a view onto the file's shared page-cache image, and the one place a force crosses to disk.
     *
     * <p>An earlier version kept the stable image on disk and overlaid a list of unforced operations on every
     * read. It was correct and unusably slow — the overlay is O(pending x length) per read and H2's compaction
     * reads the whole store. Holding the image in memory makes reads and writes plain array copies and moves
     * all the work to the force, which is where the interesting event is anyway.
     */
    static final class PowerCutFileChannel extends FileBaseDefault {

        private final FileChannel stable;
        private final FileImage image;
        private volatile boolean dead;

        PowerCutFileChannel(FileChannel stable, FileImage image) {
            this.stable = stable;
            this.image = image;
        }

        void die() {
            dead = true;
        }

        private void checkAlive() throws IOException {
            if (dead) {
                throw new ClosedChannelException();
            }
        }

        @Override
        public long size() throws IOException {
            checkAlive();
            synchronized (image) {
                return image.size;
            }
        }

        @Override
        public int read(ByteBuffer dst, long position) throws IOException {
            checkAlive();
            synchronized (image) {
                if (position >= image.size) {
                    return -1;
                }
                int length = (int) Math.min(dst.remaining(), image.size - position);
                dst.put(image.bytes, (int) position, length);
                return length;
            }
        }

        @Override
        public int write(ByteBuffer src, long position) throws IOException {
            checkAlive();
            int length;
            synchronized (image) {
                length = src.remaining();
                image.grow((int) position + length);
                src.get(image.bytes, (int) position, length);
                image.size = Math.max(image.size, (int) position + length);
                image.dirtyLow = Math.min(image.dirtyLow, (int) position);
                image.dirtyHigh = Math.max(image.dirtyHigh, (int) position + length);
                BYTES_WRITTEN.addAndGet(length);
                if (forceEveryWrite) {
                    AUTO_FORCES.incrementAndGet();
                    promote();
                }
            }
            // The armed cut fires *after* the write lands, so the state left behind is one H2 genuinely
            // produced rather than one this harness invented by refusing a write it had already accepted.
            if (WRITES_UNTIL_CUT.get() > 0 && WRITES_UNTIL_CUT.decrementAndGet() == 0) {
                cutPower();
            }
            return length;
        }

        @Override
        protected void implTruncate(long newSize) throws IOException {
            checkAlive();
            synchronized (image) {
                if (newSize < image.size) {
                    image.size = (int) newSize;
                }
            }
        }

        /**
         * Copies the dirty range of the image into the real file — the crossing from volatile to stable.
         *
         * <p>Caller holds the image monitor. Deliberately no {@code stable.force()}: what is under test is
         * <em>when</em> the bytes cross, not whether this container's kernel really syncs, and performing the
         * fsync as well measured the filesystem rather than H2.
         */
        private void promote() throws IOException {
            int high = Math.min(image.dirtyHigh, image.size);
            if (image.dirtyHigh >= 0 && image.dirtyLow < high) {
                // wrap(array, offset, length) starts the buffer at offset, and the image is 1:1 with file
                // offsets, so the buffer position is also the absolute file position.
                ByteBuffer out = ByteBuffer.wrap(image.bytes, image.dirtyLow, high - image.dirtyLow);
                while (out.hasRemaining()) {
                    stable.write(out, out.position());
                }
                BYTES_FORCED.addAndGet(high - image.dirtyLow);
            }
            if (stable.size() > image.size) {
                stable.truncate(image.size);
            }
            image.dirtyLow = Integer.MAX_VALUE;
            image.dirtyHigh = -1;
        }

        /** The only path from volatile to stable. This is the line a power cut cannot cross backwards. */
        @Override
        public void force(boolean metaData) throws IOException {
            checkAlive();
            FORCES.incrementAndGet();
            if (forceDisabled) {
                return; // the control arm: acknowledged, not performed
            }
            synchronized (image) {
                promote();
            }
            // Deliberately no stable.force(). What is under test is *when H2 crosses the line* — which writes it
            // has decided are durable before it returns from a commit — not whether this machine's kernel really
            // syncs. Writing through to the real file is the line; the host page cache behind it is reliable
            // because this process is not actually losing power. Performing the fsync as well cost ~100s a run
            // and measured the container's filesystem.
        }

        /**
         * File locking is an OS concern, not a durability one, so it delegates straight through.
         *
         * <p>{@link org.h2.store.fs.FileBase} stubs these with {@code UnsupportedOperationException}, and H2
         * locks the database file while opening it — so without these the database cannot be opened at all,
         * which is how this harness first failed.
         */
        @Override
        public java.nio.channels.FileLock tryLock(long position, long size, boolean shared) throws IOException {
            checkAlive();
            return stable.tryLock(position, size, shared);
        }

        @Override
        public java.nio.channels.FileLock lock(long position, long size, boolean shared) throws IOException {
            checkAlive();
            return stable.lock(position, size, shared);
        }

        /**
         * Closing does not force, and does not drop the page cache.
         *
         * <p>Both halves matter. If close forced, this harness would report every configuration durable, since
         * H2 closes its files on shutdown. If close dropped the cache, every close would behave like a power
         * cut — which it did, until the control arm failed and said so.
         */
        @Override
        protected void implCloseChannel() throws IOException {
            OPEN.remove(this);
            stable.close();
        }
    }
}
