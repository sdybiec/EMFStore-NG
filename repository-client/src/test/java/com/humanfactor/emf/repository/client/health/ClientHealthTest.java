package com.humanfactor.emf.repository.client.health;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The state projection and its precedence — option B of {@code docs/design/client-diagnostics-and-metrics.md}.
 *
 * <p>What is worth testing here is not that a shed produces {@code DEGRADED}; it is the parts a reader of the code
 * would have to guess: <b>when each condition clears</b>, and <b>which wins when several hold at once</b>. Those
 * are the design, and an undeclared precedence is one that changes by accident.
 */
class ClientHealthTest {

    /**
     * Nothing exchanged yet reports {@code UNKNOWN}, not {@code ONLINE}.
     *
     * <p>The initial value was the one design question in this class. {@code ONLINE} would have claimed a
     * successful exchange that never happened — the diagnostics note's own distinction between <em>nobody was
     * looking</em> and <em>nothing went wrong</em>, shipped as a default.
     */
    @Test
    void aClientThatHasNotSpokenToTheServerSaysSo() {
        ClientHealth health = new ClientHealth();
        assertEquals(ClientState.UNKNOWN, health.state());
        assertEquals(0, health.metrics().snapshot().exchangesSucceeded());
    }

    @Test
    void aSuccessfulExchangeIsOnlineAndClearsPressure() {
        ClientHealth health = new ClientHealth();
        health.exchangeShed();
        assertEquals(ClientState.DEGRADED, health.state());
        health.exchangeSucceeded();
        assertEquals(ClientState.ONLINE, health.state(), "a clean answer clears pressure");
    }

    /**
     * A failure is offline; only a successful exchange clears it.
     *
     * <p>Specifically <b>not</b> cleared by an answered error: that is what {@code exchangeAnswered} is for, and
     * the two are separated below because a client being refused is reachable and one getting no answer is not.
     */
    @Test
    void noAnswerIsOfflineAndAnAnsweredErrorIsNot() {
        ClientHealth health = new ClientHealth();
        health.exchangeFailed();
        assertEquals(ClientState.OFFLINE, health.state());

        health.exchangeAnswered(); // a 409, say
        assertEquals(ClientState.ONLINE, health.state(),
                "the server answered, so the client is not offline — reporting offline here would tell a user "
                        + "their work was unsent when the server had just replied");
        assertEquals(0, health.metrics().snapshot().exchangesSucceeded(),
                "and an answered error is not a success: it clears the state without touching the counter");
    }

    /**
     * Drift outranks everything, including being offline — the one state that says the work may be <em>wrong</em>
     * rather than merely waiting.
     */
    @Test
    void driftOutranksEveryOtherState() {
        ClientHealth health = new ClientHealth();
        health.exchangeSucceeded();
        health.driftDetected();
        assertEquals(ClientState.DRIFTED, health.state());

        health.exchangeFailed();
        assertEquals(ClientState.DRIFTED, health.state(), "offline does not displace drift");
        health.commitRefusedLocked();
        assertEquals(ClientState.DRIFTED, health.state(), "nor does blocked");
        health.exchangeShed();
        assertEquals(ClientState.DRIFTED, health.state(), "nor does pressure");
    }

    /**
     * Only a repair clears drift — not a later agreeing check.
     *
     * <p>A client that drifted at v10 and agrees at v15 has agreed about v15. It has not established that the
     * divergence was resolved rather than committed, and clearing on agreement would make a propagated
     * divergence look like a transient one.
     */
    @Test
    void anAgreeingCheckDoesNotClearDriftAndARepairDoes() {
        ClientHealth health = new ClientHealth();
        health.driftDetected();
        health.driftAgreed();
        assertEquals(ClientState.DRIFTED, health.state(), "agreement about a later version is not a repair");
        health.driftRepaired();
        assertEquals(ClientState.UNKNOWN, health.state(),
                "with nothing else known and no exchange yet, clearing drift returns to UNKNOWN rather than "
                        + "inventing ONLINE");
    }

    /**
     * Blocked persists until a commit lands, because nothing weaker proves the lock is free.
     *
     * <p>An update succeeding says reads work. A client that stops trying to commit stays {@code BLOCKED}, which
     * is accurate rather than stale: it is blocked, and it has not established otherwise.
     */
    @Test
    void blockedClearsOnlyWhenACommitLands() {
        ClientHealth health = new ClientHealth();
        health.exchangeSucceeded();
        health.commitRefusedLocked();
        assertEquals(ClientState.BLOCKED, health.state());

        health.updateApplied(3);
        health.exchangeSucceeded();
        assertEquals(ClientState.BLOCKED, health.state(), "reads working does not prove the lock is free");

        health.commitLanded();
        assertEquals(ClientState.ONLINE, health.state());
    }

    /** A dropped stream is counted and is deliberately not a state — it costs latency, not correctness. */
    @Test
    void aDroppedStreamIsCountedAndNotReported() {
        ClientHealth health = new ClientHealth();
        health.exchangeSucceeded();
        health.streamDisconnected();
        assertEquals(ClientState.ONLINE, health.state(),
                "a follower losing its stream still commits and updates; reporting OFFLINE would cry wolf");
        assertEquals(1, health.metrics().snapshot().streamDisconnects());
    }

    /** Listeners fire on changes only, never on a repeat — an application renders a state, not an event feed. */
    @Test
    void listenersSeeChangesAndNotRepeats() {
        ClientHealth health = new ClientHealth();
        List<ClientState> seen = new ArrayList<>();
        health.onStateChange(seen::add);

        health.exchangeSucceeded();
        health.exchangeSucceeded();
        health.exchangeSucceeded();
        health.exchangeShed();
        health.exchangeShed();

        assertEquals(List.of(ClientState.ONLINE, ClientState.DEGRADED), seen);
    }

    /**
     * A throwing listener cannot break the caller, and does not stop the others.
     *
     * <p>A listener runs on the thread that caused the transition — a commit thread. The diagnostics note's rule:
     * a diagnostic that destroys the thing it was reporting on is worse than no diagnostic.
     */
    @Test
    void aThrowingListenerNeitherPropagatesNorSilencesItsPeers() {
        ClientHealth health = new ClientHealth();
        List<ClientState> second = new ArrayList<>();
        health.onStateChange(state -> {
            throw new IllegalStateException("a listener misbehaving");
        });
        health.onStateChange(second::add);

        health.exchangeSucceeded(); // must not throw
        assertEquals(List.of(ClientState.ONLINE), second, "the peer listener still ran");
        assertEquals(ClientState.ONLINE, health.state(), "and the state still moved");
    }

    /** The snapshot is a reading, not a view: later events do not change one already taken. */
    @Test
    void aSnapshotIsAReadingAndNotAView() {
        ClientHealth health = new ClientHealth();
        health.commitAttempted();
        ClientMetricsSnapshot before = health.metrics().snapshot();
        health.commitAttempted();

        assertEquals(1, before.commitsAttempted(), "the snapshot taken earlier still reads 1");
        assertEquals(2, health.metrics().snapshot().commitsAttempted());
    }

    /**
     * The drift-coverage ratio the note warns about is computable from one snapshot.
     *
     * <p>"98% unverified is a fleet where the check is barely running" is a claim about one instant; computed from
     * two independent reads it is a claim about no instant at all, which is why {@code snapshot()} exists and why
     * the three outcomes are counted separately rather than folded into agreed.
     */
    @Test
    void driftCoverageIsAskableOfASingleSnapshot() {
        ClientHealth health = new ClientHealth();
        health.driftAgreed();
        for (int i = 0; i < 49; i++) {
            health.driftUnverified();
        }
        ClientMetricsSnapshot snapshot = health.metrics().snapshot();
        assertEquals(50, snapshot.driftChecksRun());
        assertTrue(snapshot.driftChecksUnverified() * 100 / snapshot.driftChecksRun() >= 98,
                "the coverage gap is visible as a ratio, which is the whole reason unverified is not folded "
                        + "into agreed");
    }
}
