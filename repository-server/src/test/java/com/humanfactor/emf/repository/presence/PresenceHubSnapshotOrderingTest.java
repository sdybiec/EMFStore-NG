package com.humanfactor.emf.repository.presence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;


import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/**
 * A peer snapshot is <b>absolute</b> — the client applies it with {@code PresenceRegistry.replace} — so delivering
 * snapshots out of order does not merely arrive late, it <b>undoes</b> a newer view and nothing re-sends it.
 *
 * <h2>The defect this pins</h2>
 *
 * <p>{@code PresenceHub.broadcast} used to compute a snapshot and then fan it out with no lock. Two threads — a local
 * announce arriving on a Jetty socket thread, and a peer's announce arriving on the relay thread — interleaved as
 * <em>compute A → compute B → deliver B → deliver A</em>, leaving every connection holding A's older view for good.
 *
 * <p>It surfaced as an intermittent failure in {@code PresenceFleetOverJettyTest} and {@code PresenceOverJettyTest}
 * ({@code expected [ana, bob] but saw [ana]}), load-dependent because load widens the window, and was recorded in the
 * audit ledger as owed. Instrumenting the client's snapshot history showed it exactly:
 * <pre>[] → [ana, bob] → [ana]</pre>
 * The correct snapshot arrived, and a stale one landed 1–21&nbsp;ms later. That is why a longer timeout could never
 * have fixed it, and why the ledger was right to refuse one.
 *
 * <p>These tests are deterministic about the <em>property</em> (a delivered view never shrinks while peers only join)
 * and probabilistic about <em>hitting</em> the race — so the iteration count is high and the assertion is on the
 * invariant, not on timing. Against the unfixed hub they fail within a few iterations.
 */
class PresenceHubSnapshotOrderingTest {

    private static final int ITERATIONS = 300;

    /** Records every snapshot in delivery order, so a regression is visible as a shrink rather than a final mismatch. */
    private static final class RecordingSink implements PresenceHub.Sink {
        private final List<List<String>> received = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void present(List<PresencePeer> peers) {
            received.add(peers.stream().map(PresencePeer::username).sorted().toList());
        }

        List<String> last() {
            synchronized (received) {
                return received.isEmpty() ? List.of() : received.get(received.size() - 1);
            }
        }

        List<List<String>> history() {
            synchronized (received) {
                return List.copyOf(received);
            }
        }
    }

    @Test
    void twoPeersAnnouncingConcurrentlyOnOneNodeConvergeOnBothConnections() throws Exception {
        for (int i = 0; i < ITERATIONS; i++) {
            PresenceHub hub = new PresenceHub(Duration.ofSeconds(30), new AtomicLong()::get);
            RecordingSink anaSink = new RecordingSink();
            RecordingSink bobSink = new RecordingSink();
            PresenceHub.Registration ana = hub.join("P", "ca", "ana", anaSink);
            PresenceHub.Registration bob = hub.join("P", "cb", "bob", bobSink);

            race(() -> ana.announce("na", Instant.EPOCH), () -> bob.announce("nb", Instant.EPOCH));

            assertEquals(List.of("ana", "bob"), anaSink.last(),
                    () -> "ana's last snapshot lost a peer — history " + anaSink.history());
            assertEquals(List.of("ana", "bob"), bobSink.last(),
                    () -> "bob's last snapshot lost a peer — history " + bobSink.history());
        }
    }

    @Test
    void aLocalAnnounceRacingARelayedOneDoesNotUndoIt() throws Exception {
        for (int i = 0; i < ITERATIONS; i++) {
            InMemoryPresenceRelay relay = new InMemoryPresenceRelay();
            AtomicLong clock = new AtomicLong();
            PresenceHub nodeA = new PresenceHub(Duration.ofSeconds(30), clock::get, relay, "A");
            PresenceHub nodeB = new PresenceHub(Duration.ofSeconds(30), clock::get, relay, "B");

            RecordingSink anaSink = new RecordingSink();
            PresenceHub.Registration ana = nodeA.join("P", "ca", "ana", anaSink);
            PresenceHub.Registration bob = nodeB.join("P", "cb", "bob", new RecordingSink());

            // The exact shape of the fleet integration test: a local announce and a cross-node one at the same moment.
            race(() -> ana.announce("na", Instant.EPOCH), () -> bob.announce("nb", Instant.EPOCH));

            assertEquals(List.of("ana", "bob"), anaSink.last(),
                    () -> "the relayed peer was undone by the local announce — history " + anaSink.history());
        }
    }

    @Test
    void aDeliveredViewNeverShrinksWhilePeersOnlyJoin() throws Exception {
        for (int i = 0; i < ITERATIONS; i++) {
            PresenceHub hub = new PresenceHub(Duration.ofSeconds(30), new AtomicLong()::get);
            RecordingSink sink = new RecordingSink();
            PresenceHub.Registration ana = hub.join("P", "ca", "ana", sink);
            PresenceHub.Registration bob = hub.join("P", "cb", "bob", new RecordingSink());

            race(() -> ana.announce("na", Instant.EPOCH), () -> bob.announce("nb", Instant.EPOCH));

            // Nobody withdrew, so every successive snapshot must be a superset of the one before it.
            List<List<String>> history = sink.history();
            for (int k = 1; k < history.size(); k++) {
                List<String> before = history.get(k - 1);
                List<String> after = history.get(k);
                assertTrue(after.containsAll(before),
                        () -> "a snapshot dropped a peer nobody withdrew: " + before + " → " + after
                                + " (full history " + history + ")");
            }
        }
    }

    /** Runs two actions on separate threads, released together, and waits for both. */
    private static void race(Runnable first, Runnable second) throws InterruptedException {
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        for (Runnable action : List.of(first, second)) {
            Thread t = new Thread(() -> {
                try {
                    go.await();
                    action.run();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
            t.setDaemon(true);
            t.start();
        }
        go.countDown();
        assertTrue(done.await(30, TimeUnit.SECONDS), "the racing announces did not finish");
    }
}
