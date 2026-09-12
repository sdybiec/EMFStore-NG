package com.humanfactor.emf.repository.client.health;

/**
 * An immutable reading of a client's counters — option A of
 * {@code docs/design/client-diagnostics-and-metrics.md} §3.
 *
 * <p>A record rather than live accessors, because the useful question is almost always a <em>ratio between two
 * counters</em> and two live reads can straddle an increment. "98% of drift checks were unverified" is a claim
 * about one instant; computed from two independent reads it is a claim about no instant at all.
 *
 * <p>Every field here has a named consumer in {@link ClientMetrics}, which is the rule that keeps this from
 * becoming decoration. Adding a field without one is what {@code EveryClientCounterHasAProductionWriterTest} exists to
 * refuse.
 *
 * @param commitsAttempted        commits this client started, including ones it then lost
 * @param commitsLanded           commits the server accepted and this client confirmed
 * @param commitsRejectedStaleBase commits refused because head had moved — optimistic contention
 * @param commitsRefusedLocked    commits refused because another client held the lock
 * @param updatesApplied          updates that brought operations down and applied them
 * @param updatesUpToDate         updates that found nothing new
 * @param operationsReceived      operations in the spans this client applied
 * @param retriesExhausted        retry budgets spent without converging
 * @param exchangesSucceeded      server exchanges that returned a normal answer
 * @param exchangesShed           exchanges refused with an overload 503
 * @param exchangesRefusedDraining exchanges refused because the node is draining
 * @param exchangesFailed         exchanges that got no answer at all
 * @param reauthentications       expired sessions re-established from stored credentials
 * @param streamDisconnects       event-stream connections lost
 * @param streamReconnects        event-stream connections re-established
 * @param driftChecksAgreed       drift checks where both digests matched
 * @param driftChecksDrifted      drift checks where they differed
 * @param driftChecksUnverified   drift checks that could not run — no digest was available
 * @param historyMismatches       history-chain comparisons that disagreed
 */
public record ClientMetricsSnapshot(
        long commitsAttempted,
        long commitsLanded,
        long commitsRejectedStaleBase,
        long commitsRefusedLocked,
        long updatesApplied,
        long updatesUpToDate,
        long operationsReceived,
        long retriesExhausted,
        long exchangesSucceeded,
        long exchangesShed,
        long exchangesRefusedDraining,
        long exchangesFailed,
        long reauthentications,
        long streamDisconnects,
        long streamReconnects,
        long driftChecksAgreed,
        long driftChecksDrifted,
        long driftChecksUnverified,
        long historyMismatches) {

    /**
     * Drift checks that ran at all, agreeing or not — the denominator for coverage.
     *
     * <p>Provided because the ratio that matters is {@code unverified / (agreed + drifted + unverified)}, and the
     * note's warning about it is the reason these three are counted separately in the first place: a fleet
     * reporting mostly {@code unverified} is a fleet where the check is barely running, and folding that into
     * "agreed" would report success for versions nothing examined.
     */
    public long driftChecksRun() {
        return driftChecksAgreed + driftChecksDrifted + driftChecksUnverified;
    }

    /**
     * The three answered outcomes counted here — 2xx, shed and drain — as a denominator for a shed or drain rate.
     *
     * <p><b>Not every answer.</b> A 403, a 409 or a 423 is an answer and is not counted by any of the three:
     * those are protocol outcomes counted where they are decided, and {@code ClientHealth.exchangeAnswered}
     * records the reachability they imply without a counter. Named precisely because "answered in any way" is
     * what this method looked like it meant, and a denominator that quietly omits a class of events produces a
     * rate that is wrong in a direction nobody checks.
     */
    public long exchangesAnsweredHealthily() {
        return exchangesSucceeded + exchangesShed + exchangesRefusedDraining;
    }
}
