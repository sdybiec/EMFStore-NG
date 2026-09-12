package com.humanfactor.emf.repository.client.health;

import java.util.concurrent.atomic.AtomicLong;

/**
 * A Vellum client's counters — option A of {@code docs/design/client-diagnostics-and-metrics.md} §3, and the
 * substrate {@link ClientHealth}'s state is projected from.
 *
 * <h2>Every counter names its consumer</h2>
 * That note's rule is that <b>a counter nothing compares is decoration</b>: the cost of a counter is not the
 * increment, it is that it must go on being true. So each method below says which question it answers — a
 * {@link ClientState} an application renders, or an operations question somebody actually asks. A counter with no
 * consumer does not belong here, and {@code EveryClientCounterHasAProductionWriterTest} refuses one that no production path
 * writes.
 *
 * <h2>Why this is not the client's log</h2>
 * {@code repository-client} contains no logging at all, deliberately: a library that picks a logging backend
 * imposes it on every embedder. Counters need no backend, which is why this option comes first in that note's
 * order — it is the observability that can be added without making that decision for anybody.
 *
 * <h2>Where it lives, and why not one package up</h2>
 * In {@code client.health} rather than {@code client}, because {@code vellum-engine-mergecore}'s source closure
 * includes {@code com/humanfactor/emf/repository/client/*.java} — a single-level wildcard that would sweep this
 * class into the J2CL transpile, where {@link AtomicLong} does not exist. A sub-package is outside that wildcard
 * <em>by construction</em> rather than by an {@code <exclude>} somebody has to remember, which is the difference
 * between a rule and a habit. The browser client is a separate implementation and will want its own counters.
 *
 * <p>Thread-safe: a client commits on one thread while a stream delivers on another, so every counter is atomic
 * and {@link #snapshot()} is the only consistent way to read them together.
 */
public final class ClientMetrics {

    private final AtomicLong commitsAttempted = new AtomicLong();
    private final AtomicLong commitsLanded = new AtomicLong();
    private final AtomicLong commitsRejectedStaleBase = new AtomicLong();
    private final AtomicLong commitsRefusedLocked = new AtomicLong();
    private final AtomicLong updatesApplied = new AtomicLong();
    private final AtomicLong updatesUpToDate = new AtomicLong();
    private final AtomicLong operationsReceived = new AtomicLong();
    private final AtomicLong retriesExhausted = new AtomicLong();
    private final AtomicLong exchangesSucceeded = new AtomicLong();
    private final AtomicLong exchangesShed = new AtomicLong();
    private final AtomicLong exchangesRefusedDraining = new AtomicLong();
    private final AtomicLong exchangesFailed = new AtomicLong();
    private final AtomicLong reauthentications = new AtomicLong();
    private final AtomicLong streamDisconnects = new AtomicLong();
    private final AtomicLong streamReconnects = new AtomicLong();
    private final AtomicLong driftChecksAgreed = new AtomicLong();
    private final AtomicLong driftChecksDrifted = new AtomicLong();
    private final AtomicLong driftChecksUnverified = new AtomicLong();
    private final AtomicLong historyMismatches = new AtomicLong();

    // ---- the commit path ----------------------------------------------------------------------------------

    /** A commit was started. <b>Consumer:</b> the denominator for every rejection rate below. */
    public void commitAttempted() {
        commitsAttempted.incrementAndGet();
    }

    /** A commit landed. <b>Consumer:</b> "is this client making progress?" — the question behind a stuck user. */
    public void commitLanded() {
        commitsLanded.incrementAndGet();
    }

    /**
     * A commit was refused because head had moved.
     *
     * <p><b>Consumer:</b> optimistic contention, which the server already counts per project; counting it here too
     * is what distinguishes <em>this client</em> losing races from the project being busy. The fleet benchmark
     * measured 45–60% stale-base rejections as the normal cost of the optimistic path, so a high rate is not by
     * itself a fault — a high rate on one client while its peers commit is.
     */
    public void commitRejectedStaleBase() {
        commitsRejectedStaleBase.incrementAndGet();
    }

    /** A commit was refused because someone else held the lock. <b>Consumer:</b> {@link ClientState#BLOCKED}. */
    public void commitRefusedLocked() {
        commitsRefusedLocked.incrementAndGet();
    }

    /**
     * A retry budget was spent without converging.
     *
     * <p><b>Consumer:</b> the one counter an operator should alert on. Every other failure here is a condition the
     * client handles; this is the client giving up, and it is the shape the hundred-client sweep found leaving 98
     * of 100 contending clients landing nothing.
     */
    public void retriesExhausted() {
        retriesExhausted.incrementAndGet();
    }

    // ---- the update path ----------------------------------------------------------------------------------

    /** An update applied a span. <b>Consumer:</b> with the next two, how much history this client is pulling. */
    public void updateApplied(int operations) {
        updatesApplied.incrementAndGet();
        if (operations > 0) {
            operationsReceived.addAndGet(operations);
        }
    }

    /**
     * An update found nothing new.
     *
     * <p><b>Consumer:</b> the poll-to-work ratio. A client whose updates are almost all up-to-date is polling
     * more often than the project changes, which is a tuning answer rather than a defect.
     */
    public void updateUpToDate() {
        updatesUpToDate.incrementAndGet();
    }

    // ---- the transport -----------------------------------------------------------------------------------

    /** An exchange returned a normal answer. <b>Consumer:</b> {@link ClientState#ONLINE}. */
    public void exchangeSucceeded() {
        exchangesSucceeded.incrementAndGet();
    }

    /**
     * An exchange was shed with an overload 503.
     *
     * <p><b>Consumer:</b> {@link ClientState#DEGRADED}, and separately from the drain below because the two carry
     * opposite instructions — a shed says wait here, a drain says leave this node. Counting them as one 503 would
     * lose the only thing that makes the distinction worth carrying on the wire.
     */
    public void exchangeShed() {
        exchangesShed.incrementAndGet();
    }

    /** An exchange was refused by a draining node. <b>Consumer:</b> {@link ClientState#DEGRADED}; see above. */
    public void exchangeRefusedDraining() {
        exchangesRefusedDraining.incrementAndGet();
    }

    /** An exchange got no answer. <b>Consumer:</b> {@link ClientState#OFFLINE}. */
    public void exchangeFailed() {
        exchangesFailed.incrementAndGet();
    }

    /**
     * A session was re-established from stored credentials.
     *
     * <p><b>Consumer:</b> {@link ClientState#REAUTHENTICATING}, and session-lifetime tuning: a client
     * re-authenticating on most exchanges has a session shorter than its idle period.
     */
    public void reauthenticated() {
        reauthentications.incrementAndGet();
    }

    /** An event stream dropped. <b>Consumer:</b> with the next, follower stability — see the note on it. */
    public void streamDisconnected() {
        streamDisconnects.incrementAndGet();
    }

    /**
     * An event stream was re-established.
     *
     * <p><b>Consumer:</b> the <em>pair</em> is the signal, not either half. Reconnects lagging disconnects means
     * followers are dropping and not coming back; the two rising together means a flapping network the client is
     * surviving. One counter could not tell those apart.
     */
    public void streamReconnected() {
        streamReconnects.incrementAndGet();
    }

    // ---- drift and history -------------------------------------------------------------------------------

    /** A drift check found both digests equal. <b>Consumer:</b> the coverage ratio; see the two below. */
    public void driftAgreed() {
        driftChecksAgreed.incrementAndGet();
    }

    /** A drift check found them different. <b>Consumer:</b> {@link ClientState#DRIFTED}. */
    public void driftDetected() {
        driftChecksDrifted.incrementAndGet();
    }

    /**
     * A drift check could not run — no digest was available for that version.
     *
     * <p><b>Consumer:</b> the number that says whether drift detection is working at all. At the default snapshot
     * interval of 5, opportunistic detection verifies roughly one update in five, so a large unverified count is
     * expected rather than alarming — and a fleet at 98% unverified is one where the check is barely running, which
     * is a snapshot-interval or thorough-mode decision and not a drift incident. Folding this into "agreed" would
     * report success for versions nothing examined, which is the exact failure the drift feature exists to end.
     */
    public void driftUnverified() {
        driftChecksUnverified.incrementAndGet();
    }

    /**
     * A history-chain comparison disagreed.
     *
     * <p><b>Consumer:</b> distinct from drift on purpose. A state divergence and a history divergence want
     * different repairs — rebuild the base, versus investigate what the transport delivered — and one counter for
     * both would lose which of the two questions failed.
     */
    public void historyMismatch() {
        historyMismatches.incrementAndGet();
    }

    /** A consistent reading of every counter. The only correct way to compare two of them. */
    public ClientMetricsSnapshot snapshot() {
        return new ClientMetricsSnapshot(
                commitsAttempted.get(),
                commitsLanded.get(),
                commitsRejectedStaleBase.get(),
                commitsRefusedLocked.get(),
                updatesApplied.get(),
                updatesUpToDate.get(),
                operationsReceived.get(),
                retriesExhausted.get(),
                exchangesSucceeded.get(),
                exchangesShed.get(),
                exchangesRefusedDraining.get(),
                exchangesFailed.get(),
                reauthentications.get(),
                streamDisconnects.get(),
                streamReconnects.get(),
                driftChecksAgreed.get(),
                driftChecksDrifted.get(),
                driftChecksUnverified.get(),
                historyMismatches.get());
    }
}
