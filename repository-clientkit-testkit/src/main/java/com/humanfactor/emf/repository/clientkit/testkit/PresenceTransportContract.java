package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceChannel;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceTransport;
import com.humanfactor.emf.repository.model.ModelElementId;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The behavioural contract every {@link PresenceTransport} must satisfy (ADR 0004 conformance TCK).
 *
 * <p><b>What this contract deliberately does not assert.</b> Presence is ephemeral and best-effort: nothing here
 * requires a frame to arrive, requires two snapshots to arrive in any order, or requires a peer's view to converge
 * within any particular time. Asserting those would pin guarantees the seam does not make, and would produce a
 * flaky suite that people learn to re-run.
 *
 * <p><b>What it does assert</b> is everything the seam's javadoc promises that is <em>not</em> about delivery — and
 * that turns out to be most of it. A snapshot is a <em>full, authoritative peer list</em>, not a delta.
 * {@code announce} is idempotent per node: re-announcing the same node keeps the original {@code since} (a
 * heartbeat), while announcing a different node restamps it (a move). {@code withdraw} removes the local presence
 * and leaves the channel usable. {@code close} withdraws and is idempotent. And the announcing user's identity
 * comes from the transport's own session, never from the caller — a client cannot announce as someone else.
 *
 * <p>Every observation is made through a <em>peer's</em> subscription and awaited with a bounded timeout, so the
 * same cases run against a synchronous in-memory hub and a real WebSocket without either being privileged.
 */
public abstract class PresenceTransportContract {

    /** How long a case waits for a peer's view to show an expected state before failing. */
    protected Duration timeout() {
        return Duration.ofSeconds(5);
    }

    /** A transport authenticated as {@code username}. Each call yields an independent client. */
    protected abstract PresenceTransport transportFor(String username);

    /** The project every case subscribes to. */
    protected String projectId() {
        return "P";
    }

    private static final ModelElementId NODE_A = ModelElementId.fromString("node-a");
    private static final ModelElementId NODE_B = ModelElementId.fromString("node-b");

    /** A subscriber that keeps the latest snapshot it was handed. */
    private final class Watcher implements AutoCloseable {
        private final List<List<Presence>> snapshots = new CopyOnWriteArrayList<>();
        private final PresenceChannel channel;

        Watcher(String username) {
            this.channel = transportFor(username).open(projectId(), snapshots::add);
        }

        List<Presence> latest() {
            return snapshots.isEmpty() ? List.of() : snapshots.get(snapshots.size() - 1);
        }

        /** The most recent snapshot's entry for {@code username}, if it has one. */
        Optional<Presence> sees(String username) {
            return latest().stream().filter(p -> p.username().equals(username)).findFirst();
        }

        @Override
        public void close() {
            channel.close();
        }
    }

    /** Waits for {@code condition}, failing with {@code what} if it does not hold within {@link #timeout()}. */
    private void await(String what, Supplier<Boolean> condition) {
        Instant deadline = Instant.now().plus(timeout());
        while (Instant.now().isBefore(deadline)) {
            if (Boolean.TRUE.equals(condition.get())) {
                return;
            }
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                fail("interrupted while waiting for " + what);
            }
        }
        fail("timed out after " + timeout() + " waiting for " + what);
    }

    /** Spins until the wall clock has moved past {@code instant}, so a restamp is observably later. */
    private static void awaitClockPast(Instant instant) {
        while (!Instant.now().isAfter(instant)) {
            Thread.onSpinWait();
        }
    }

    // ---- opening -------------------------------------------------------------------------------------------------

    @Test
    void openingAChannelSubscribesToTheProjectsPeerView() {
        try (Watcher ana = new Watcher("ana")) {
            ana.channel.announce(NODE_A);
            await("a subscriber to see its own announcement", () -> ana.sees("ana").isPresent());
        }
    }

    @Test
    void aSnapshotIsTheFullPeerListNotADelta() {
        try (Watcher ana = new Watcher("ana"); Watcher bob = new Watcher("bob")) {
            ana.channel.announce(NODE_A);
            bob.channel.announce(NODE_B);

            // The point: the snapshot that carries bob also still carries ana. A delta-shaped transport would
            // deliver only the change, and a caller doing registry.replace(...) would lose every other peer.
            await("a snapshot carrying both peers",
                    () -> ana.sees("ana").isPresent() && ana.sees("bob").isPresent());
            List<Presence> full = ana.latest();
            assertEquals(2, full.stream().map(Presence::username).distinct().count(),
                    "a snapshot must be the authoritative list: " + full);
        }
    }

    // ---- announce is idempotent per node -------------------------------------------------------------------------

    @Test
    void reAnnouncingTheSameNodeKeepsTheOriginalSince() {
        try (Watcher ana = new Watcher("ana"); Watcher bob = new Watcher("bob")) {
            ana.channel.announce(NODE_A);
            await("bob to see ana", () -> bob.sees("ana").isPresent());
            Instant first = bob.sees("ana").orElseThrow().since();

            awaitClockPast(first);
            ana.channel.announce(NODE_A); // a heartbeat, not a move

            // Nothing may arrive at all — this is best-effort — but whatever bob holds must still carry the
            // original stamp, because the user has not moved.
            assertEquals(first, awaitStable(bob, "ana").since(),
                    "re-announcing the same node restamped 'since' — a heartbeat was reported as a move");
        }
    }

    @Test
    void announcingADifferentNodeRestampsSince() {
        try (Watcher ana = new Watcher("ana"); Watcher bob = new Watcher("bob")) {
            ana.channel.announce(NODE_A);
            await("bob to see ana at the first node", () -> bob.sees("ana").isPresent());
            Instant first = bob.sees("ana").orElseThrow().since();

            awaitClockPast(first);
            ana.channel.announce(NODE_B); // a move

            await("bob to see ana at the second node",
                    () -> bob.sees("ana").filter(p -> NODE_B.equals(p.structureNode())).isPresent());
            assertTrue(bob.sees("ana").orElseThrow().since().isAfter(first),
                    "moving to a different node must restamp 'since'");
        }
    }

    // ---- withdraw and close --------------------------------------------------------------------------------------

    @Test
    void withdrawRemovesTheLocalPresenceButLeavesTheChannelUsable() {
        try (Watcher ana = new Watcher("ana"); Watcher bob = new Watcher("bob")) {
            ana.channel.announce(NODE_A);
            await("bob to see ana", () -> bob.sees("ana").isPresent());

            ana.channel.withdraw();
            await("ana to disappear from bob's view", () -> bob.sees("ana").isEmpty());

            // Still open: the same channel can announce again.
            ana.channel.announce(NODE_B);
            await("ana to reappear on the same channel", () -> bob.sees("ana").isPresent());
        }
    }

    @Test
    void closingWithdrawsTheLocalPresence() {
        try (Watcher bob = new Watcher("bob")) {
            Watcher ana = new Watcher("ana");
            ana.channel.announce(NODE_A);
            await("bob to see ana", () -> bob.sees("ana").isPresent());

            ana.close();
            await("ana to disappear once her channel closes", () -> bob.sees("ana").isEmpty());
        }
    }

    @Test
    void closeIsIdempotent() {
        Watcher ana = new Watcher("ana");
        ana.channel.announce(NODE_A);
        ana.close();
        assertDoesNotThrow(ana::close, "a second close must be a no-op, not an error");
    }

    // ---- identity ------------------------------------------------------------------------------------------------

    @Test
    void theAnnouncedIdentityComesFromTheTransportNotTheCaller() {
        // announce() takes only a node: there is no parameter through which a client could claim another name.
        try (Watcher ana = new Watcher("ana"); Watcher bob = new Watcher("bob")) {
            ana.channel.announce(NODE_A);
            bob.channel.announce(NODE_B);
            await("both peers to be visible",
                    () -> bob.sees("ana").isPresent() && bob.sees("bob").isPresent());

            List<String> names = new ArrayList<>(bob.latest().stream().map(Presence::username).sorted().toList());
            assertEquals(List.of("ana", "bob"), names, "each presence is attributed to its own session");
            assertFalse(names.contains(""), "an unattributed presence must never be published");
        }
    }

    /** ana's entry once bob's view has stopped changing — the best a best-effort transport can be asked for. */
    private Presence awaitStable(Watcher watcher, String username) {
        int seen = watcher.snapshots.size();
        Instant deadline = Instant.now().plus(Duration.ofMillis(250));
        while (Instant.now().isBefore(deadline)) {
            if (watcher.snapshots.size() != seen) {
                seen = watcher.snapshots.size();
                deadline = Instant.now().plus(Duration.ofMillis(250));
            }
            Thread.onSpinWait();
        }
        return watcher.sees(username).orElseThrow(() -> new AssertionError(username + " vanished from the view"));
    }
}
