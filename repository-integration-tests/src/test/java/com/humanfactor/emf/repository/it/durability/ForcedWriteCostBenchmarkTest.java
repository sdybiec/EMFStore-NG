package com.humanfactor.emf.repository.it.durability;

import com.humanfactor.emf.repository.h2.H2ForcingFileSystem;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>What forcing every write costs</b> — the wall-clock half of a number this tree had only ever counted.
 *
 * <h2>Why this exists</h2>
 * {@code ForcingFilesystemDurabilityTest#theCostIsCountedInFsyncsPerCommit} reports <b>3.2 fsyncs per
 * acknowledged commit</b> and says, correctly, that it cannot time them: its power-cut model promotes bytes with
 * an array copy rather than issuing a real {@code fsync}. Syncs-per-commit is the portable half of the answer —
 * it is the same on every machine — and it was left as the whole answer, with the conversion to milliseconds
 * done in prose against a figure borrowed from the client's pending log.
 *
 * <p>That left the question an operator actually asks unanswered. This runs the <b>shipped</b>
 * {@link H2ForcingFileSystem}, which issues real {@code force(false)} calls, against a plain file-backed store,
 * and measures. It is the durability suite's third tier: {@code H2PowerLossDurabilityTest} established that H2
 * does not fsync on commit, {@code ForcingFilesystemDurabilityTest} and {@code ProductionForcingFilesystemTest}
 * established that forcing fixes it, and this one prices it.
 *
 * <h2>What it measures, and what it asserts</h2>
 * <b>It asserts nothing about time.</b> A threshold on a shared machine is a flake generator, and this tree has
 * already recorded one timing benchmark that failed intermittently for exactly that reason. What is asserted is
 * everything that would make the timings meaningless:
 *
 * <ul>
 *   <li>the forced arm really forced — the shipped counter advanced, at least once per commit;</li>
 *   <li><b>the control arm forced nothing</b>, so the two arms are two arms. This is the assertion that carries
 *       the file: a run where the plain URL had somehow acquired the scheme would report a cost of zero and look
 *       like a triumph;</li>
 *   <li>both arms stored the same rows, so forcing changed when data is durable and not what it is.</li>
 * </ul>
 *
 * <h2>Measured — three runs, on a container disk whose fsync is 0.25 ms</h2>
 * <pre>
 * per-commit latency        fsyncs/commit   unforced mean    forced mean    forced p99
 *   4 KiB rows                 2.2 - 2.4    0.105-0.276 ms   0.556-0.687    0.93-1.11 ms
 *   64 KiB rows                    1.0      0.475-1.211 ms   1.079-2.153    2.50-5.22 ms
 *
 * throughput (4 KiB rows)   fsyncs/commit    unforced c/s     forced c/s
 *   1 thread                       3.0       1332 - 2480       948 - 1005
 *   2 threads                      2.1       1862 - 2085       852 -  927
 *   4 threads                      1.8       1988 - 2504       960 - 1025
 *   8 threads                  1.4 - 1.5     1719 - 2657       994 - 1198
 * </pre>
 *
 * Ranges rather than figures, because one arm is far steadier than the other and that is itself the result: the
 * forced arm is fsync-bound and varies by a few percent, while the unforced arm swings 2.6x with whatever else
 * the machine is doing. A <em>ratio</em> between them is therefore the least trustworthy number here (2.3x to
 * 5.9x for the same workload across three runs) and is reported only for orientation. Three findings, in the
 * order they should change a decision:
 *
 * <p><b>1. The effect that matters is throughput, not latency.</b> Forced throughput is flat at roughly
 * <b>900-1,200 commits/s at every thread count</b>, while the unforced arm runs 2,000-2,600 and does not care
 * how many clients there are. That is the signature of a serialized resource: forcing turns the store file into
 * a sync-rate-limited bottleneck, so concurrency stops buying throughput. Call it a steady <b>~2.4x throughput
 * cost, invariant to client count</b>. The sizing guide's "a floor on commit latency, not a throughput tax that
 * batching hides" is right about the mechanism and understates the consequence.
 *
 * <p><b>2. The sync count is the portable half, and it is genuinely stable.</b> Every timing above moved between
 * runs; the fsyncs-per-commit column did not. It is also not a constant across <em>workloads</em> - 3.2 for a
 * Vellum commit, 2.2 for a small row, 1.0 for a 64 KiB row, because MVStore coalesces - so a bigger write costs
 * more per commit and fewer syncs. <b>Cost is roughly fsyncs-per-commit x your device's fsync latency</b>: at
 * 2.3 syncs and 0.247 ms that predicts +0.57 ms and the observed delta is +0.3 to +0.5 ms, a little below
 * prediction, so the model is an upper bound rather than an identity.
 *
 * <p><b>3. The disk dominates everything above.</b> An fsync at 0.25 ms is a virtual disk very probably not
 * carrying a barrier to physical media, which is the one condition forced writes exist for. Network block
 * storage is 0.5-2 ms and a spinning disk 5-10 ms, which moves a Vellum commit's floor to ~2-6 ms and ~16-32 ms
 * while leaving the sync <em>count</em> untouched. Multiply the count by your own fsync and divide your fsync
 * rate by it; those are your floor and your ceiling.
 *
 * <p><b>A correction worth keeping.</b> An earlier ad-hoc version of this benchmark, run outside the suite,
 * reported the forced arm collapsing to 0.24x at four threads and appearing to recover at eight. Neither
 * reproduces here: the ratio is ~0.4x at every width. The 8-thread "recovery" was the unforced arm degrading on
 * a busy machine, not forcing getting cheaper - which is precisely why this is a committed benchmark with its
 * numbers under review rather than a figure quoted once from a terminal.
 *
 * <p>Opt-in: {@code mvn -pl repository-integration-tests -am test -Dtest=ForcedWriteCostBenchmarkTest
 * -Dvellum.bench=true}. Tunables: {@code -Dvellum.bench.forced.commits} (300),
 * {@code -Dvellum.bench.forced.threadCommits} (200).
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class ForcedWriteCostBenchmarkTest {

    private static final String SETTINGS = ";WRITE_DELAY=0;DB_CLOSE_ON_EXIT=FALSE;TRACE_LEVEL_FILE=0";

    private final int commits = Integer.getInteger("vellum.bench.forced.commits", 300);
    private final int threadCommits = Integer.getInteger("vellum.bench.forced.threadCommits", 200);

    @TempDir
    Path dir;

    /** A plain file-backed store, and the same store reached through the shipped forcing scheme. */
    private String plainUrl(String name) throws IOException {
        return "jdbc:h2:file:" + Files.createDirectories(dir.resolve(name)).toAbsolutePath() + "/store" + SETTINGS;
    }

    private String forcedUrl(String name) throws IOException {
        H2ForcingFileSystem.register();
        return "jdbc:h2:file:" + H2ForcingFileSystem.SCHEME + ":"
                + Files.createDirectories(dir.resolve(name)).toAbsolutePath() + "/store" + SETTINGS;
    }

    /**
     * Per-commit latency and sync count, at two payload sizes, forced against unforced.
     *
     * <p>Run twice per size: the first round pays for class loading, the MVStore file header and the OS opening
     * a cold file, and reporting that as the cost of forcing would attribute a fixed startup to a per-commit
     * charge. Only the second round is reported.
     */
    @Test
    void forcedWritesCostPerCommit() throws Exception {
        System.out.printf("%n==== the cost of forcing every write ====%n"
                + "  raw fsync on this device: %.3f ms%n", deviceFsyncMillis(200));

        for (int payload : new int[] {4096, 65_536}) {
            System.out.printf("%n  -- %d-byte rows, %d commits%n", payload, commits);
            Timing unforced = null;
            Timing forced = null;
            for (int round = 1; round <= 2; round++) {
                unforced = commitLoop(plainUrl("plain-" + payload + "-" + round), payload, commits);
                forced = commitLoop(forcedUrl("forced-" + payload + "-" + round), payload, commits);
            }
            report("unforced", unforced);
            report("forced", forced);
            System.out.printf("     %-10s %.1fx slower per commit, %.1f fsyncs/commit%n",
                    "delta", forced.mean() / unforced.mean(), forced.forced / (double) commits);

            assertMechanism(unforced, forced, commits);
        }
    }

    /**
     * <b>The finding worth the run.</b> Throughput against concurrent committers, forced and unforced.
     *
     * <p>Latency is the obvious question and the less important one. An fsync serializes on the store file, so
     * the interesting measurement is what happens when more clients arrive: the unforced arm scales with threads
     * and the forced arm does not.
     */
    @Test
    void forcedWritesStopThroughputScaling() throws Exception {
        System.out.printf("%n==== throughput under concurrent committers (4 KiB rows) ====%n"
                        + "  %-8s %14s %14s %9s %s%n",
                "threads", "unforced c/s", "forced c/s", "ratio", "fsyncs/commit");

        for (int threads : new int[] {1, 2, 4, 8}) {
            int total = threads * threadCommits;
            Timing unforced = concurrentCommits(plainUrl("cp-" + threads), threads, threadCommits);
            Timing forced = concurrentCommits(forcedUrl("cf-" + threads), threads, threadCommits);

            System.out.printf("  %-8d %14.0f %14.0f %8.2fx %9.1f%n", threads,
                    total / unforced.wallSeconds, total / forced.wallSeconds,
                    unforced.wallSeconds / forced.wallSeconds, forced.forced / (double) total);

            assertMechanism(unforced, forced, total);
        }
    }

    /**
     * The assertions that keep the numbers meaningful, applied to every pair.
     *
     * <p>The middle one is the reason this method exists rather than being inlined once. A control arm that had
     * quietly acquired the forcing scheme — a copied URL, a globally registered filesystem reached by a path it
     * was not meant to cover — would make both arms the forced arm, and the run would report a cost near zero
     * and read as excellent news. <b>A benchmark whose control is not verifiably the control measures nothing</b>,
     * and here the control is checkable directly: the shipped counter must not have moved.
     */
    private static void assertMechanism(Timing unforced, Timing forced, int expectedRows) {
        assertEquals(0, unforced.forced,
                "the unforced arm issued " + unforced.forced + " forced writes, so it is not a control: both "
                        + "arms ran through the forcing filesystem and the measured cost of forcing is zero by "
                        + "construction");
        assertTrue(forced.forced >= expectedRows,
                "the forced arm issued " + forced.forced + " forced writes for " + expectedRows + " commits, "
                        + "fewer than one per commit — the scheme is registered but is not on this store's path, "
                        + "so the timings below are two measurements of the same thing");
        assertEquals(unforced.rows, forced.rows,
                "the two arms stored different row counts (" + unforced.rows + " vs " + forced.rows + "), so "
                        + "they did not do the same work and their times are not comparable");
        assertEquals(expectedRows, forced.rows, "a commit was acknowledged and its row is not in the store");
    }

    // ---- measurement -------------------------------------------------------

    /** One arm's result: per-commit nanos (when measured serially), wall time, rows landed, forces issued. */
    private record Timing(long[] perCommitNanos, double wallSeconds, int rows, long forced) {
        double mean() {
            return Arrays.stream(perCommitNanos).average().orElse(0) / 1e6;
        }

        double percentile(double p) {
            long[] sorted = perCommitNanos.clone();
            Arrays.sort(sorted);
            return sorted[Math.min(sorted.length - 1, (int) (sorted.length * p))] / 1e6;
        }
    }

    private static void report(String label, Timing t) {
        System.out.printf("     %-10s mean %6.3f ms   p50 %6.3f   p95 %6.3f   p99 %6.3f%n",
                label, t.mean(), t.percentile(0.50), t.percentile(0.95), t.percentile(0.99));
    }

    /** {@code n} single-row transactions, timing each {@code commit()} — the acknowledged-commit boundary. */
    private Timing commitLoop(String url, int payload, int n) throws SQLException {
        byte[] blob = new byte[payload];
        new Random(7).nextBytes(blob);
        long[] nanos = new long[n];
        long before = H2ForcingFileSystem.forcedWrites();
        long start = System.nanoTime();
        try (Connection c = DriverManager.getConnection(url, "sa", "")) {
            c.setAutoCommit(false);
            createTable(c);
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO v VALUES (?, ?)")) {
                for (int i = 0; i < n; i++) {
                    ps.setLong(1, i);
                    ps.setBytes(2, blob);
                    ps.executeUpdate();
                    long t0 = System.nanoTime();
                    c.commit();
                    nanos[i] = System.nanoTime() - t0;
                }
            }
        }
        double wall = (System.nanoTime() - start) / 1e9;
        return new Timing(nanos, wall, rowCount(url), H2ForcingFileSystem.forcedWrites() - before);
    }

    /** {@code threads} committers in parallel, each committing {@code perThread} rows. */
    private Timing concurrentCommits(String url, int threads, int perThread) throws Exception {
        byte[] blob = new byte[4096];
        new Random(11).nextBytes(blob);
        try (Connection c = DriverManager.getConnection(url, "sa", "")) {
            createTable(c);
        }
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<?>> running = new ArrayList<>();
        long before = H2ForcingFileSystem.forcedWrites();
        for (int t = 0; t < threads; t++) {
            long base = (long) t * 1_000_000L;
            running.add(pool.submit(() -> {
                try (Connection c = DriverManager.getConnection(url, "sa", "")) {
                    c.setAutoCommit(false);
                    try (PreparedStatement ps = c.prepareStatement("INSERT INTO v VALUES (?, ?)")) {
                        go.await();
                        for (int i = 0; i < perThread; i++) {
                            ps.setLong(1, base + i);
                            ps.setBytes(2, blob);
                            ps.executeUpdate();
                            c.commit();
                        }
                    }
                }
                return null;
            }));
        }
        long start = System.nanoTime();
        go.countDown();
        for (Future<?> f : running) {
            f.get(5, TimeUnit.MINUTES);
        }
        double wall = (System.nanoTime() - start) / 1e9;
        pool.shutdown();
        return new Timing(new long[] {(long) (wall * 1e9)}, wall, rowCount(url),
                H2ForcingFileSystem.forcedWrites() - before);
    }

    private static void createTable(Connection c) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS v (id BIGINT PRIMARY KEY, body VARBINARY)");
        }
        if (!c.getAutoCommit()) {
            c.commit();
        }
    }

    private static int rowCount(String url) throws SQLException {
        try (Connection c = DriverManager.getConnection(url, "sa", "");
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM v")) {
            return rs.next() ? rs.getInt(1) : -1;
        }
    }

    /**
     * What one {@code fsync} costs on this machine — the number every figure above converts through.
     *
     * <p>Reported rather than asserted, and worth reading before the rest: a result from a disk whose fsync is
     * far below a millisecond is a result from a device that is probably not carrying a barrier to physical
     * media, which is the one condition forced writes exist for.
     */
    private double deviceFsyncMillis(int iterations) throws IOException {
        Path probe = dir.resolve("fsync-probe");
        try (FileChannel ch = FileChannel.open(probe, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            ByteBuffer page = ByteBuffer.allocate(4096);
            long t0 = System.nanoTime();
            for (int i = 0; i < iterations; i++) {
                page.clear();
                ch.write(page, 0);
                ch.force(false);
            }
            return (System.nanoTime() - t0) / 1e6 / iterations;
        }
    }
}
