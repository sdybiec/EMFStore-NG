package com.humanfactor.emf.repository.server.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.server.VersioningEngine;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

/**
 * <b>A declaration is one fact, so a reader never sees half of one.</b>
 *
 * <h2>The failure this prevents, which is permanent rather than transient</h2>
 *
 * {@code setContainment} and {@code setFragmenting} are separate writes, and {@code declarationFingerprint}
 * used to read the two halves through separate accessors. A publish racing a read therefore produced
 * {@code fingerprintOf(newContainment, oldFragmenting)} — a pair that was never published. On the read side
 * that is a transient spurious decline and the caller falls back. On the <b>write</b> side it is not transient:
 * {@code assignmentFor} stamps a new snapshot with a fingerprint of whatever pair it read, so a torn commit
 * stores membership under a fingerprint nothing can ever match, and every scoped read of that version declines
 * for the life of the version with nothing to distinguish it from a project that declared no cut.
 *
 * <p>So the tear is removed rather than tested for: {@code setDeclaration} is one statement and
 * {@code declaration} is one read, in both stores. These tests are what says so.
 *
 * <h2>Why the race test is bounded and ungated</h2>
 *
 * It is not a torture test. The invariant is not statistical — <b>every</b> observation must be one of the two
 * published pairs — so a few thousand interleavings in a couple of seconds either find a mixed pair or
 * establish that the window is closed, and a gated soak would add a nineteenth gated method and invalidate the
 * skip-count invariant every torture run is confirmed by. Recorded as a decision in the ledger
 * (2026-10-27) before being written this way.
 *
 * <p>Falsified by removing either override and letting the store inherit the interface default, which publishes
 * in two calls and reads in two: the race test then reports a mixed pair.
 *
 * <h2>Why the publisher waits for the readers, which is a reported Windows failure and not tidiness</h2>
 *
 * The readers' loops were {@code while (!stop.get())}, and {@code stop} is set by the publisher when it is done.
 * A reader scheduled late therefore read <b>nothing</b> — and the anti-vacuity assertion, which exists to notice
 * exactly that, fired as <i>"the readers observed nothing, so this asserted nothing"</i> on a Windows build
 * while passing everywhere this project's CI runs.
 *
 * <p>Measured rather than reasoned about, by timing the publisher's loop on both stores:
 * {@code JdbcPersistenceProvider} takes <b>~1.13 s</b> to make its 4000 flips, and
 * {@code InMemoryPersistenceProvider} takes <b>~17 ms</b> — a {@code synchronized} block over two map writes.
 * Seventeen milliseconds is about one default Windows scheduler quantum, so three readers released from the
 * same latch can all be descheduled across the entire window; on Linux they wake in microseconds and recorded
 * ~10,500 observations in the same run, which is why this cannot be reproduced on the CI machines.
 *
 * <p>Two changes close it, and neither touches what is asserted. The readers' loops are {@code do/while}, so one
 * observation happens however late the thread starts. And each reader counts down a latch after its first
 * in-loop read, which the <b>publisher waits for before it stops</b> — so the flipping provably overlaps every
 * reader instead of merely being expected to. The anti-vacuity assertion stays, because a structural guarantee
 * and an assertion that it held are not the same thing; it now names which store it is talking about, which the
 * reported failure could not.
 *
 * <p>Checked by cutting the publisher's designed flip count to <b>one</b>: the test still records observations,
 * where the old loop would have been guaranteed vacuous.
 */
class ADeclarationIsPublishedAtomicallyTest {

    private static final String P = "declared";
    private static final String C1 = "releases,contains";
    private static final String F1 = "releases";
    private static final String C2 = "tracks,holds";
    private static final String F2 = "tracks";

    // ---- both stores publish and read a declaration whole ---------------------------------------------------

    @Test
    void the_jdbc_store_publishes_both_halves_and_reads_them_back() {
        JdbcPersistenceProvider provider = jdbc();
        assertTrue(provider.declaration(P).isEmpty(), "nothing published yet");

        provider.setDeclaration(P, C1, F1);

        assertEquals(new PersistenceProvider.Declaration(C1, F1), provider.declaration(P).orElseThrow());
        assertEquals(C1, provider.containment(P).orElseThrow(), "the single-half accessors still answer");
        assertEquals(F1, provider.fragmenting(P).orElseThrow());
    }

    @Test
    void the_in_memory_store_publishes_both_halves_and_reads_them_back() {
        InMemoryPersistenceProvider provider = new InMemoryPersistenceProvider();
        provider.setDeclaration(P, C1, F1);

        assertEquals(new PersistenceProvider.Declaration(C1, F1), provider.declaration(P).orElseThrow());
    }

    /**
     * One half is not a declaration — the rule {@code declaration} enforces and the reason the publish is one
     * call. Checked on both stores because this is exactly the kind of thing one store gets right.
     */
    @Test
    void one_half_is_not_a_declaration_in_either_store() {
        for (PersistenceProvider provider : List.of(jdbc(), new InMemoryPersistenceProvider())) {
            provider.setContainment(P, C1);
            assertTrue(provider.declaration(P).isEmpty(),
                    "containment alone says what holds a partition together and nothing about where one ends");
            assertTrue(provider.declarationFingerprint(P).isEmpty(), "and so there is no fingerprint");

            provider.setDeclaration(P, C1, F1);
            assertTrue(provider.declaration(P).isPresent());

            provider.setDeclaration(P, C1, null);
            assertTrue(provider.declaration(P).isEmpty(), "retracting either half retracts the declaration");
        }
    }

    /**
     * A blank half is as absent as a null one. The JDBC store reads what a column holds, and an empty string in
     * a column is what an operator's {@code UPDATE} or a cleared form leaves behind; treating it as a published
     * feature list would make {@code fingerprintOf} produce {@code "c=;f="} — a fingerprint for a declaration
     * that names nothing, which would then match snapshots stamped under it.
     */
    @Test
    void a_blank_half_is_absent_rather_than_a_declaration_of_nothing() {
        for (PersistenceProvider provider : List.of(jdbc(), new InMemoryPersistenceProvider())) {
            provider.setDeclaration(P, C1, "   ");
            assertTrue(provider.declaration(P).isEmpty(), "whitespace is not a feature list");
            assertTrue(provider.declarationFingerprint(P).isEmpty());
        }
    }

    // ---- the race -------------------------------------------------------------------------------------------

    /**
     * A publisher flipping the declaration between two pairs while readers read it. Every observation must be
     * one of the two pairs; a third value means a reader saw one half of a publish.
     *
     * <p>Run against both stores, because they close the window differently — the JDBC store with one
     * {@code UPDATE} and one {@code SELECT}, the in-memory store with one lock across two maps — and a shared
     * interface default is exactly the sort of thing that makes one of two implementations safe.
     */
    @Test
    void no_reader_observes_half_a_publish() throws Exception {
        for (PersistenceProvider provider : List.of(jdbc(), new InMemoryPersistenceProvider())) {
            provider.setDeclaration(P, C1, F1);

            Set<String> published = Set.of(C1 + "/" + F1, C2 + "/" + F2);
            ConcurrentLinkedQueue<String> seen = new ConcurrentLinkedQueue<>();
            AtomicBoolean stop = new AtomicBoolean();
            CountDownLatch go = new CountDownLatch(1);
            // THE PUBLISHER WAITS FOR THE READERS, and this latch is why the test is not a coin toss. See the
            // class note: the in-memory store's whole flip takes ~17 ms, which is about one Windows scheduler
            // quantum, so readers released from `go` could miss the entire window and observe nothing.
            CountDownLatch readersRacing = new CountDownLatch(3);

            Thread publisher = new Thread(() -> {
                await(go);
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                // 4000 flips as designed, and KEEP FLIPPING past them until every reader has recorded one
                // observation — otherwise "a few thousand interleavings" is a hope rather than a fact. The
                // deadline is the escape hatch for a reader that died before it could count down.
                for (int i = 0; !stop.get()
                        && (i < 4000 || (readersRacing.getCount() > 0 && System.nanoTime() < deadline)); i++) {
                    provider.setDeclaration(P, i % 2 == 0 ? C2 : C1, i % 2 == 0 ? F2 : F1);
                }
                stop.set(true);
            });
            List<Thread> readers = Stream.of(1, 2, 3).map(n -> new Thread(() -> {
                await(go);
                boolean counted = false;
                // do/while, not while: one observation happens on this thread no matter how late it is scheduled.
                do {
                    provider.declaration(P).ifPresent(
                            d -> seen.add(d.containmentFeatures() + "/" + d.fragmentingFeatures()));
                    if (!counted) {
                        readersRacing.countDown(); // this reader is in the loop; the publisher may now finish
                        counted = true;
                    }
                } while (!stop.get());
            })).toList();

            publisher.start();
            readers.forEach(Thread::start);
            go.countDown();
            publisher.join(TimeUnit.SECONDS.toMillis(30));
            stop.set(true);
            for (Thread reader : readers) {
                reader.join(TimeUnit.SECONDS.toMillis(30));
            }

            assertFalse(seen.isEmpty(), provider.getClass().getSimpleName()
                    + ": the readers observed nothing, so this asserted nothing");
            List<String> torn = seen.stream().filter(s -> !published.contains(s)).distinct().toList();
            assertEquals(List.of(), torn,
                    provider.getClass().getSimpleName() + " handed a reader a pair that was never published. "
                            + "A containment set from after the publish beside a fragmenting set from before it "
                            + "is a fingerprint nothing matches -- and a commit that reads one stamps its "
                            + "snapshot with it permanently");
        }
    }

    /**
     * And the fingerprint a reader compares is assembled from one observation, which is the property that
     * actually matters: {@code declarationFingerprint} is what {@code SnapshotIndex.partitioningUnder} is
     * given, so a torn fingerprint is the thing that would reach a stored snapshot.
     */
    @Test
    void the_fingerprint_is_built_from_one_observation() throws Exception {
        PersistenceProvider provider = jdbc();
        provider.setDeclaration(P, C1, F1);

        Set<String> expected = Set.of(
                com.humanfactor.emf.repository.server.codec.CurrentPartitioning.fingerprintOf(C1, F1),
                com.humanfactor.emf.repository.server.codec.CurrentPartitioning.fingerprintOf(C2, F2));
        ConcurrentLinkedQueue<String> seen = new ConcurrentLinkedQueue<>();
        AtomicBoolean stop = new AtomicBoolean();
        CountDownLatch readerRacing = new CountDownLatch(1);

        Thread publisher = new Thread(() -> {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            // Same shape as the test above, and this one needed it more: there is no start latch here and
            // publisher.start() precedes reader.start(), so the reader was racing a head start.
            for (int i = 0; !stop.get()
                    && (i < 2000 || (readerRacing.getCount() > 0 && System.nanoTime() < deadline)); i++) {
                provider.setDeclaration(P, i % 2 == 0 ? C2 : C1, i % 2 == 0 ? F2 : F1);
            }
            stop.set(true);
        });
        Thread reader = new Thread(() -> {
            boolean counted = false;
            do {
                provider.declarationFingerprint(P).ifPresent(seen::add);
                if (!counted) {
                    readerRacing.countDown();
                    counted = true;
                }
            } while (!stop.get());
        });
        publisher.start();
        reader.start();
        publisher.join(TimeUnit.SECONDS.toMillis(30));
        stop.set(true);
        reader.join(TimeUnit.SECONDS.toMillis(30));

        assertFalse(seen.isEmpty(), "no fingerprint was observed, so this asserted nothing");
        assertEquals(List.of(), seen.stream().filter(f -> !expected.contains(f)).distinct().toList(),
                "a fingerprint was built from two different observations of the project");
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static JdbcPersistenceProvider jdbc() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:declaration-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
        // Through the engine, because the row these columns live on is created by a share.
        new VersioningEngine(provider, 1).share(P, new InMemoryProject(),
                new LogMessage("scott", Instant.ofEpochSecond(1), "shared"));
        return provider;
    }
}
